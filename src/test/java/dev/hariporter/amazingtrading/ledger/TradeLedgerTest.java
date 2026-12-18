package dev.hariporter.amazingtrading.ledger;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import dev.hariporter.amazingtrading.ledger.TradeLedger.*;

public final class TradeLedgerTest {
    private static final UUID OWNER=UUID.fromString("609a9430-3536-4d58-911e-f60c0e0b0028");
    private static final UUID VISITOR=UUID.fromString("c72952f4-ad53-4086-a983-3ef178481536");
    private static final StockKey ORE=new StockKey("minecraft:raw_iron","0".repeat(64));
    private static final StockKey RENAMED=new StockKey("minecraft:raw_iron","1".repeat(64));
    private static final PriceQuote Q=new PriceQuote(7,BigInteger.valueOf(11),new BigDecimal("2.00"));
    private static final PriceQuote MISSING=new PriceQuote(7,BigInteger.ZERO,new BigDecimal("2"));
    private static int count;

    private static void eq(Object actual,Object expected,String note) {
        count++;
        if(!java.util.Objects.equals(actual,expected)) throw new AssertionError(note+": expected "+expected+", got "+actual);
    }
    private static Account apply(Account a,Decision d) {
        eq(d.status(),Status.READY,"authorized proposal");
        Result reply=TradeLedger.commit(a,d.plan(),d.plan().quantity()>0?7:0);
        eq(reply.status(),Status.APPLIED,"commit matches quote epoch and snapshot");
        return reply.account();
    }
    private static void invalid(Runnable r,String note) {
        try {r.run();throw new AssertionError(note);}
        catch(IllegalArgumentException ok){count++;}
    }

    public static void main(String[] args) {
        Account empty=Account.empty(OWNER);
        eq(empty.points(),BigInteger.ZERO,"initial point state");
        eq(empty.units(ORE),0L,"no initial unlocked stock");
        eq(TradeLedger.shred(empty,VISITOR,true,ORE,1,1,64,Q).status(),Status.WRONG_OWNER,"not owner's machine account");
        eq(TradeLedger.shredForPolicy(empty,OWNER,false,ORE,1,1,64,Q,
                TradeLedger.OfflineIntakePolicy.HOLD_INPUT).status(),Status.OWNER_OFFLINE,"optional holding policy is explicit");
        eq(TradeLedger.shred(empty,OWNER,true,ORE,0,1,64,Q).status(),Status.INVALID_AMOUNT,"zero quantity");
        eq(TradeLedger.shred(empty,OWNER,true,ORE,2,1,64,Q).status(),Status.SOURCE_SHORT,"deposits require real source quantity");
        eq(TradeLedger.shred(empty,OWNER,true,ORE,1,1,64,MISSING).status(),Status.NO_SALE_PRICE,"never consume an unvalued item");
        eq(TradeLedger.shred(empty,OWNER,true,ORE,65,65,64,Q).status(),Status.STOCK_LIMIT,"preserve bounded stock capacity");
        Account a=apply(empty,TradeLedger.shred(empty,OWNER,true,ORE,10,10,64,Q));
        eq(a.units(ORE),10L,"stock is physical buy-back supply, not a perpetual unlock");
        eq(a.points(),BigInteger.valueOf(110),"10 units yielded 110 RP");
        eq(empty.units(ORE),0L,"immutable previous snapshot");
        eq(TradeLedger.buy(a,VISITOR,ORE,1,64,Q).status(),Status.WRONG_OWNER,"shop privacy");
        eq(TradeLedger.buy(a,OWNER,RENAMED,1,64,Q).status(),Status.NO_STOCK,"component-exact item identity");
        eq(TradeLedger.buy(a,OWNER,ORE,11,64,Q).status(),Status.NO_STOCK,"not enough physical stock");
        eq(TradeLedger.buy(a,OWNER,ORE,2,1,Q).status(),Status.NO_INVENTORY_ROOM,"full output does not debit");
        eq(TradeLedger.buy(a,OWNER,ORE,6,64,Q).status(),Status.INSUFFICIENT_POINTS,"credits cannot become negative");
        Decision d=TradeLedger.buy(a,OWNER,ORE,4,64,Q);
        eq(d.plan().total(),BigInteger.valueOf(88),"normal two-times buy cost");
        Result stalePrice=TradeLedger.commit(a,d.plan(),8);
        eq(stalePrice.status(),Status.PRICES_CHANGED,"reload epoch must be current");
        eq(stalePrice.account(),a,"no debit on stale price");
        Account b=apply(a,d);
        eq(b.points(),BigInteger.valueOf(22),"exact point debit");
        eq(b.units(ORE),6L,"exact withdrawal");
        Result replay=TradeLedger.commit(b,d.plan(),7);
        eq(replay.status(),Status.LEDGER_CHANGED,"old snapshot cannot be applied twice");
        eq(replay.account(),b,"replay rejected without changing stock");
        Account c=apply(b,TradeLedger.buy(b,OWNER,ORE,1,64,Q));
        eq(c.points(),BigInteger.ZERO,"exact funds sufficient");
        eq(c.units(ORE),5L,"stock remains even after credits drain");
        eq(new PriceQuote(7,BigInteger.valueOf(3),new BigDecimal("1.5")).unitBuy(),BigInteger.valueOf(4),"legacy positive truncate");
        eq(MISSING.unitBuy(),BigInteger.ONE,"legacy fallback buy price for already-stocked unvalued item");
        Account z=new Account(OWNER,9,BigInteger.ONE,Map.of(ORE,1L));
        Account e=apply(z,TradeLedger.buy(z,OWNER,ORE,1,1,MISSING));
        eq(e.stock(),Map.of(),"empty stock entry removed at exact depletion");
        eq(e.points(),BigInteger.ZERO,"fallback purchase consumes exactly one point");
        BigInteger huge=BigInteger.ONE.shiftLeft(100);
        PriceQuote q2=new PriceQuote(7,huge,BigDecimal.valueOf(2));
        Account h=apply(empty,TradeLedger.shred(empty,OWNER,true,ORE,Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,q2));
        eq(h.points(),huge.multiply(BigInteger.valueOf(Long.MAX_VALUE)),"large values never overflow machine integers");
        eq(TradeLedger.shred(h,OWNER,true,ORE,1,1,Long.MAX_VALUE,q2).status(),Status.STOCK_LIMIT,"no count overflow");
        HashMap<StockKey,Long> mutable=new HashMap<>(Map.of(ORE,3L));
        Account immutable=new Account(OWNER,0,BigInteger.ZERO,mutable);
        mutable.clear();
        eq(immutable.units(ORE),3L,"snapshot copies input stock");
        invalid(()->new StockKey("minecraft:raw_iron","bad"),"validate digest shape");
        invalid(()->new Account(OWNER,0,BigInteger.valueOf(-1),Map.of()),"cannot restore negative balance");
        invalid(()->new PriceQuote(7,BigInteger.ONE,new BigDecimal("0.5")),"never configure a buy below cost");
        System.out.println("PASS: "+count+" deterministic ledger assertions. Not a Minecraft runtime test.");
    }
}
