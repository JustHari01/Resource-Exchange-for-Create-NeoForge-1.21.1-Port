/*
 * SPDX-License-Identifier: MIT
 * Independent scope adapter for the original dimension-local market and player wallets.
 */
package dev.hariporter.amazingtrading.ledger;

import dev.hariporter.amazingtrading.ledger.TradeLedger.Account;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable market state. Projection into TradeLedger never confuses wallet and market ownership. */
public final class TradeMarketBook {
    public static final int MAX_WALLETS=100_000, MAX_MARKETS=1_024, MAX_VARIANTS=100_000, MAX_POINTS_DIGITS=4_096;
    private static final Pattern DIMENSION=Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private final long revision;
    private final Map<UUID,BigInteger> wallets;
    private final Map<String,Map<StockKey,Long>> markets;

    private TradeMarketBook(long revision,Map<UUID,BigInteger> wallets,Map<String,Map<StockKey,Long>> markets) {
        this.revision=revision;
        this.wallets=Map.copyOf(wallets);
        this.markets=Map.copyOf(markets);
    }

    public static TradeMarketBook empty(){return new TradeMarketBook(0,Map.of(),Map.of());}

    /** Strict outer-loader entry point. Subsequent commits cannot exceed these limits. */
    public static TradeMarketBook fromSaved(long revision,Map<UUID,BigInteger> wallets,Map<String,Map<StockKey,Long>> markets) {
        if(revision<0||wallets.size()>MAX_WALLETS||markets.size()>MAX_MARKETS)
            throw new IllegalArgumentException("Invalid market book revision or size");
        for(var row:wallets.entrySet()) {
            Objects.requireNonNull(row.getKey());
            if(!isSupportedBalance(row.getValue())||row.getValue().signum()==0)
                throw new IllegalArgumentException("Invalid saved wallet");
        }
        Map<String,Map<StockKey,Long>> frozen=new HashMap<>();
        for(var row:markets.entrySet()) {
            String key=validateDimension(row.getKey());
            Map<StockKey,Long> units=Map.copyOf(row.getValue());
            if(units.isEmpty()||units.size()>MAX_VARIANTS||units.values().stream().anyMatch(n->n<=0))
                throw new IllegalArgumentException("Invalid saved stock");
            frozen.put(key,units);
        }
        return new TradeMarketBook(revision,wallets,frozen);
    }

    public long revision(){return revision;}
    public Map<UUID,BigInteger> wallets(){return wallets;}
    public Map<String,Map<StockKey,Long>> markets(){return markets;}

    public record Snapshot(String dimension,Account account) {
        public Snapshot {
            validateDimension(dimension);
            Objects.requireNonNull(account);
        }
    }

    public Snapshot snapshot(String dimension,UUID actor) {
        validateDimension(dimension);
        Objects.requireNonNull(actor);
        return new Snapshot(dimension,new Account(actor,revision,wallets.getOrDefault(actor,BigInteger.ZERO),
                markets.getOrDefault(dimension,Map.of())));
    }

    /**
     * Only commit a result from TradeLedger after a trusted server-side transaction.
     * Global revision deliberately serializes all markets; a stale projection can
     * neither duplicate shared stock nor spend the same wallet in two dimensions.
     */
    public Optional<TradeMarketBook> commit(Snapshot expected,Account verifiedNext) {
        Objects.requireNonNull(expected);Objects.requireNonNull(verifiedNext);
        UUID actor=expected.account().owner();
        String dimension=expected.dimension();
        if(revision==Long.MAX_VALUE || verifiedNext.revision()!=revision+1 || !actor.equals(verifiedNext.owner())
                || !expected.equals(snapshot(dimension,actor)) || !isSupportedBalance(verifiedNext.points())
                || verifiedNext.stock().size()>MAX_VARIANTS) return Optional.empty();
        Map<UUID,BigInteger> nextWallets=new HashMap<>(wallets);
        if(verifiedNext.points().signum()==0)nextWallets.remove(actor);
        else nextWallets.put(actor,verifiedNext.points());
        Map<String,Map<StockKey,Long>> nextMarkets=new HashMap<>(markets);
        if(verifiedNext.stock().isEmpty())nextMarkets.remove(dimension);
        else nextMarkets.put(dimension,verifiedNext.stock());
        if(nextWallets.size()>MAX_WALLETS||nextMarkets.size()>MAX_MARKETS)return Optional.empty();
        return Optional.of(new TradeMarketBook(verifiedNext.revision(),nextWallets,nextMarkets));
    }

    private static boolean isSupportedBalance(BigInteger n) {
        return n!=null&&n.signum()>=0&&n.toString().length()<=MAX_POINTS_DIGITS;
    }
    private static String validateDimension(String key) {
        Objects.requireNonNull(key);
        if(key.length()>192||!DIMENSION.matcher(key).matches())throw new IllegalArgumentException("Invalid dimension key");
        return key;
    }
}
