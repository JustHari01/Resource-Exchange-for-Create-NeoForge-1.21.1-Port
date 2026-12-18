/*
 * SPDX-License-Identifier: MIT
 */
package dev.hariporter.amazingtrading.ledger;

import dev.hariporter.amazingtrading.ledger.TradeLedger.Account;
import dev.hariporter.amazingtrading.ledger.TradeLedger.Decision;
import dev.hariporter.amazingtrading.ledger.TradeLedger.PriceQuote;
import dev.hariporter.amazingtrading.ledger.TradeLedger.Status;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.UUID;

public final class TradeMarketBookTest {
    private static final UUID ALICE=new UUID(1,2), BOB=new UUID(2,3);
    private static final String OVER="minecraft:overworld", NETHER="minecraft:the_nether";
    private static final StockKey INGOT=new StockKey("minecraft:iron_ingot","a".repeat(64)),
            SEEDS=new StockKey("minecraft:wheat_seeds","b".repeat(64)),
            ENCHANTED=new StockKey("minecraft:iron_ingot","c".repeat(64));
    private static final PriceQuote Q=new PriceQuote(10,BigInteger.TEN,BigDecimal.valueOf(2));
    private static int assertions;

    public static void main(String[] argv) {
        var empty=TradeMarketBook.empty();
        var overworldAlice=empty.snapshot(OVER,ALICE);
        var netherBob=empty.snapshot(NETHER,BOB);
        t(overworldAlice.account().points().signum()==0,"brand new player has no money");
        t(overworldAlice.account().stock().isEmpty(),"brand new market is empty");
        t(!overworldAlice.equals(empty.snapshot(NETHER,ALICE)),"snapshot carries the exact dimension");
        var aSell=TradeLedger.shred(overworldAlice.account(),ALICE,true,INGOT,2,2,100,Q);
        var one=apply(empty,overworldAlice,aSell);
        t(one.snapshot(OVER,BOB).account().units(INGOT)==2,"another player sees local stock");
        t(one.snapshot(OVER,BOB).account().points().signum()==0,"another player has not inherited seller's wallet");
        t(one.snapshot(NETHER,ALICE).account().units(INGOT)==0,"dimensions do not share inventories");
        t(one.snapshot(NETHER,ALICE).account().points().equals(BigInteger.valueOf(20)),"seller's wallet follows across dimensions");
        t(one.commit(overworldAlice,next(overworldAlice.account(),aSell)).isEmpty(),"same operation cannot be replayed");
        t(one.commit(netherBob,next(netherBob.account(),TradeLedger.shred(netherBob.account(),BOB,true,SEEDS,1,1,100,Q))).isEmpty(),
                "stale transaction from another dimension cannot win a wallet race");
        var bob=one.snapshot(NETHER,BOB);
        var two=apply(one,bob,TradeLedger.shred(bob.account(),BOB,true,SEEDS,4,4,100,Q));
        t(two.snapshot(OVER,BOB).account().points().equals(BigInteger.valueOf(40)),"buyer's earned wallet follows dimension");
        t(two.snapshot(OVER,ALICE).account().points().equals(BigInteger.valueOf(20)),"one wallet never overwrites the other");
        t(two.snapshot(OVER,BOB).account().units(SEEDS)==0,"nether deposit does not stock the overworld");
        var bobOver=two.snapshot(OVER,BOB);
        var bobNether=two.snapshot(NETHER,BOB);
        var bobBuy=TradeLedger.buy(bobOver.account(),BOB,INGOT,2,2,Q);
        var bobAnotherBuy=TradeLedger.buy(bobNether.account(),BOB,SEEDS,2,2,Q);
        var three=apply(two,bobOver,bobBuy);
        t(three.snapshot(OVER,ALICE).account().units(INGOT)==0,"purchase removes units from rival's view of shared stock");
        t(three.snapshot(OVER,ALICE).account().points().equals(BigInteger.valueOf(20)),"buyer does not debit the seller");
        t(three.snapshot(NETHER,BOB).account().points().signum()==0,"debit reflected in every dimension");
        t(three.snapshot(NETHER,BOB).account().units(SEEDS)==4,"other dimension untouched");
        t(three.commit(bobNether,next(bobNether.account(),bobAnotherBuy)).isEmpty(),"cannot spend across scopes with an old wallet");
        t(!three.markets().containsKey(OVER),"empty market removed without affecting other dimensions");
        t(!three.wallets().containsKey(BOB),"zero wallet removed without changing finite stock");
        var alice=three.snapshot(NETHER,ALICE);
        var four=apply(three,alice,TradeLedger.shred(alice.account(),ALICE,true,ENCHANTED,1,1,100,Q));
        t(four.snapshot(NETHER,BOB).account().units(ENCHANTED)==1,"component-specific quantity in shared inventory");
        t(four.snapshot(NETHER,BOB).account().units(INGOT)==0,"not conflated with different components");
        var restored=TradeMarketBook.fromSaved(four.revision(),four.wallets(),four.markets());
        t(restored.snapshot(OVER,ALICE).equals(four.snapshot(OVER,ALICE)),"pure restart equivalent wallet");
        t(restored.snapshot(NETHER,BOB).equals(four.snapshot(NETHER,BOB)),"pure restart equivalent stock");
        t(!restored.wallets().equals(empty.wallets()),"old immutable state is unchanged");
        fail(()->TradeMarketBook.fromSaved(-1,Map.of(),Map.of()),"negative revision rejected");
        fail(()->TradeMarketBook.fromSaved(1,Map.of(ALICE,BigInteger.ZERO),Map.of()),"noncanonical zero row rejected");
        fail(()->TradeMarketBook.fromSaved(1,Map.of(),Map.of(NETHER,Map.of(INGOT,0L))),"nonpositive stock rejected");
        var current=restored.snapshot(NETHER,ALICE);
        t(restored.commit(current,new Account(BOB,restored.revision()+1,BigInteger.ONE,current.account().stock())).isEmpty(),"changed owner rejected");
        t(restored.commit(current,new Account(ALICE,restored.revision()+1,BigInteger.TEN.pow(4_096),current.account().stock())).isEmpty(),
                "new wallet cannot exceed the save reader's limit");
        var away=restored.snapshot(NETHER,ALICE);
        var offline=TradeLedger.shred(away.account(),ALICE,false,INGOT,2,2,100,Q);
        t(offline.plan()!=null&&offline.plan().total().signum()==0,"default valid offline plan grants zero RP");
        var stocked=apply(restored,away,offline);
        t(stocked.snapshot(NETHER,BOB).account().units(INGOT)==2,"offline deposits become shared local stock");
        t(stocked.snapshot(NETHER,ALICE).account().points().equals(away.account().points()),"absent owner wallet unchanged");
        t(stocked.snapshot(NETHER,BOB).account().points().signum()==0,"online competitor earns nothing from intake");
        t(stocked.snapshot(OVER,ALICE).account().units(INGOT)==0,"offline deposit still isolated to correct dimension");
        var reloaded=TradeMarketBook.fromSaved(stocked.revision(),stocked.wallets(),stocked.markets());
        t(reloaded.snapshot(NETHER,ALICE).equals(stocked.snapshot(NETHER,ALICE)),"offline intake roundtrip conserves stock and credit");
        var buyer=stocked.snapshot(NETHER,ALICE);
        var bought=apply(stocked,buyer,TradeLedger.buy(buyer.account(),ALICE,INGOT,1,1,Q));
        t(bought.snapshot(NETHER,BOB).account().units(INGOT)==1,"later buyback removes exactly one offline unit");
        t(bought.snapshot(NETHER,ALICE).account().points().equals(away.account().points().subtract(BigInteger.valueOf(20))),
                "later buyback debits exactly twice safe quote");
        System.out.println("TradeMarketBookTest: "+assertions+" assertions passed");
    }
    private static TradeMarketBook apply(TradeMarketBook b,TradeMarketBook.Snapshot s,Decision d) {
        t(d.status()==Status.READY,"ledger decision ready");
        return b.commit(s,next(s.account(),d)).orElseThrow();
    }
    private static Account next(Account prior,Decision d){
        var r=TradeLedger.commit(prior,d.plan(),Q.epoch());
        if(r.status()!=Status.APPLIED)throw new AssertionError("Invalid test transaction: "+r.status());
        return r.account();
    }
    private static void t(boolean good,String label){if(!good)throw new AssertionError(label);assertions++;}
    private static void fail(Runnable action,String label){
        try{action.run();}catch(IllegalArgumentException expected){assertions++;return;}throw new AssertionError(label);
    }
}
