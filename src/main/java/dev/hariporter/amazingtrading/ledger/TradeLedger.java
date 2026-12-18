/*
 * SPDX-License-Identifier: MIT
 * Private unofficial adaptation for Create: Amazing Trading (Robocraft999).
 * Ledger implementation written independently for NeoForge migration; upstream
 * license and design provenance are provided in LICENSE / evidence-preflight.json.
 */
package dev.hariporter.amazingtrading.ledger;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Pure owner-ledger kernel. No game object or client estimate may mutate it.
 * The game adapter, not a request sender, supplies all input and output facts.
 * A plan reserves no physical items; the adapter must atomically reconcile slot
 * contents and return unused items on the same game thread before publication.
 */
public final class TradeLedger {
    private static final Pattern ITEM_ID=Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private static final Pattern COMPONENT_FINGERPRINT=Pattern.compile("[0-9a-f]{64}");
    private static final BigInteger ONE=BigInteger.ONE;
    private static final BigDecimal MAX_FACTOR=new BigDecimal("1000000");

    private TradeLedger() {}

    /**
     * componentsDigest covers the server's canonical serialized stack components,
     * not a client-provided hash. Exact stack identity is checked again in the adapter.
     */
    public record StockKey(String item, String componentsDigest) {
        public StockKey {
            Objects.requireNonNull(item);
            Objects.requireNonNull(componentsDigest);
            if (item.length()>192 || !ITEM_ID.matcher(item).matches() || !COMPONENT_FINGERPRINT.matcher(componentsDigest).matches())
                throw new IllegalArgumentException("Expected canonical item and its 64-character component digest");
        }
    }

    public record Account(UUID owner,long revision,BigInteger points,Map<StockKey,Long> stock) {
        public Account {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(points);
            Objects.requireNonNull(stock);
            if (revision<0 || points.signum()<0 || stock.values().stream().anyMatch(n->n==null||n<=0))
                throw new IllegalArgumentException("Invalid ledger state");
            stock=Map.copyOf(stock);
        }
        public static Account empty(UUID owner) {return new Account(owner,0,BigInteger.ZERO,Map.of());}
        public long units(StockKey key) {return stock.getOrDefault(key,0L);}
    }

    /** Created only by the trusted price table in the game adapter. */
    public record PriceQuote(long epoch, BigInteger unitSell, BigDecimal buyFactor) {
        public PriceQuote {
            Objects.requireNonNull(unitSell);
            Objects.requireNonNull(buyFactor);
            if (epoch<0 || unitSell.signum()<0 || buyFactor.compareTo(BigDecimal.ONE)<0
                    || buyFactor.compareTo(MAX_FACTOR)>0 || buyFactor.precision()>32
                    || buyFactor.scale() < -8 || buyFactor.scale()>12)
                throw new IllegalArgumentException("Invalid price quote");
        }

        public BigInteger unitBuy() {
            if (unitSell.signum()==0) return ONE;
            return new BigDecimal(unitSell).multiply(buyFactor).setScale(0,RoundingMode.DOWN).toBigIntegerExact().max(ONE);
        }
    }

    public enum Status {
        READY, APPLIED, WRONG_OWNER, OWNER_OFFLINE, INVALID_AMOUNT, SOURCE_SHORT,
        NO_SALE_PRICE, NO_STOCK, NO_INVENTORY_ROOM, INSUFFICIENT_POINTS,
        STOCK_LIMIT, LEDGER_CHANGED, PRICES_CHANGED
    }

    public enum OfflineIntakePolicy { STOCK_WITHOUT_CREDIT, HOLD_INPUT }
    private enum Operation { SHRED, BUY }

    public static final class Plan {
        private final Operation operation;
        private final Account before,after;
        private final StockKey key;
        private final long quantity,priceEpoch;
        private final BigInteger total;

        private Plan(Operation operation,Account before,Account after,StockKey key,long quantity,long priceEpoch,BigInteger total) {
            this.operation=operation;
            this.before=before;
            this.after=after;
            this.key=key;
            this.quantity=quantity;
            this.priceEpoch=priceEpoch;
            this.total=total;
        }
        public boolean shreds() {return operation==Operation.SHRED;}
        public StockKey key() {return key;}
        public long quantity() {return quantity;}
        public BigInteger total() {return total;}
    }

    public record Decision(Status status,Plan plan) {
        public Decision {
            if ((status==Status.READY)!=(plan!=null)) throw new IllegalArgumentException("Plan allowed only for READY");
        }
    }
    public record Result(Status status,Account account) {}

    /**
     * The endpoint owner is obtained from the server's powered machine; another player
     * inserting items does not change the recipient. A valued item entering an
     * owned machine is added to its dimension's shared stock even if nobody can
     * be credited, matching the released mod. Unvalued items are not consumed.
     */
    public static Decision shred(Account account,UUID endpointOwner,boolean ownerPresentInDimension,StockKey key,
                                 long count,long sourceUnits,long stockCapacity,PriceQuote quote) {
        return shredForPolicy(account,endpointOwner,ownerPresentInDimension,key,count,sourceUnits,stockCapacity,
                quote,OfflineIntakePolicy.STOCK_WITHOUT_CREDIT);
    }

    /** An optional HOLD_INPUT policy is isolated; it is not selected by default or registry wiring. */
    public static Decision shredForPolicy(Account account,UUID endpointOwner,boolean ownerPresentInDimension,StockKey key,
                                          long count,long sourceUnits,long stockCapacity,PriceQuote quote,OfflineIntakePolicy policy) {
        Objects.requireNonNull(account);
        Objects.requireNonNull(key);
        Objects.requireNonNull(quote);
        Objects.requireNonNull(policy);
        if (!account.owner.equals(endpointOwner)) return reject(Status.WRONG_OWNER);
        if (!ownerPresentInDimension && policy==OfflineIntakePolicy.HOLD_INPUT) return reject(Status.OWNER_OFFLINE);
        if (count<1 || stockCapacity<0 || sourceUnits<0) return reject(Status.INVALID_AMOUNT);
        if (count>sourceUnits) return reject(Status.SOURCE_SHORT);
        if (quote.unitSell.signum()==0) return reject(Status.NO_SALE_PRICE);
        if (account.revision==Long.MAX_VALUE || account.units(key)>stockCapacity || count>stockCapacity-account.units(key))
            return reject(Status.STOCK_LIMIT);
        BigInteger amount=ownerPresentInDimension?quote.unitSell.multiply(BigInteger.valueOf(count)):BigInteger.ZERO;
        Account after=applyToCopy(account,key,account.units(key)+count,account.points.add(amount));
        return good(new Plan(Operation.SHRED,account,after,key,count,quote.epoch,amount));
    }

    /** One server-authorized debit and physical stock withdrawal, or no ledger change. */
    public static Decision buy(Account account,UUID buyer,StockKey key,long count,long destinationRoom,PriceQuote quote) {
        Objects.requireNonNull(account);
        Objects.requireNonNull(key);
        Objects.requireNonNull(quote);
        if (!account.owner.equals(buyer)) return reject(Status.WRONG_OWNER);
        if (count<1 || destinationRoom<0) return reject(Status.INVALID_AMOUNT);
        if (count>account.units(key)) return reject(Status.NO_STOCK);
        if (count>destinationRoom) return reject(Status.NO_INVENTORY_ROOM);
        if (account.revision==Long.MAX_VALUE) return reject(Status.STOCK_LIMIT);
        BigInteger amount=quote.unitBuy().multiply(BigInteger.valueOf(count));
        if (amount.compareTo(account.points)>0) return reject(Status.INSUFFICIENT_POINTS);
        Account after=applyToCopy(account,key,account.units(key)-count,account.points.subtract(amount));
        return good(new Plan(Operation.BUY,account,after,key,count,quote.epoch,amount));
    }

    /**
     * Reject a document regenerated at a different pricing epoch or based on any
     * other ledger snapshot, including an already-applied revision. Invalid or
     * rejected game slot transactions should never call this method.
     */
    public static Result commit(Account current,Plan plan,long currentPriceEpoch) {
        Objects.requireNonNull(current);
        Objects.requireNonNull(plan);
        if (currentPriceEpoch!=plan.priceEpoch) return new Result(Status.PRICES_CHANGED,current);
        if (!plan.before.equals(current)) return new Result(Status.LEDGER_CHANGED,current);
        return new Result(Status.APPLIED,plan.after);
    }

    private static Account applyToCopy(Account a,StockKey k,long n,BigInteger total) {
        Map<StockKey,Long> copy=new HashMap<>(a.stock);
        if (n==0) copy.remove(k); else copy.put(k,n);
        return new Account(a.owner,a.revision+1,total,copy);
    }

    private static Decision reject(Status s) {return new Decision(s,null);}
    private static Decision good(Plan p) {return new Decision(Status.READY,p);}
}
