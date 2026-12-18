/*
 * SPDX-License-Identifier: MIT
 * Private candidate: no runtime hook until registry and gameplay gates.
 */
package dev.hariporter.amazingtrading.world;

import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Rule;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Seed;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.MinecraftServer;

/** Capture a registry-dependent input once, solve pure data asynchronously, publish on the authoritative tick. */
public final class TradeReloadCoordinator {
    private static final int MAX_VISITS=500_000;
    private final MinecraftServer server;
    private final TradePriceBook book;
    private final Executor worker;

    public TradeReloadCoordinator(MinecraftServer server,TradePriceBook book,Executor worker) {
        this.server=Objects.requireNonNull(server);
        this.book=Objects.requireNonNull(book);
        this.worker=Objects.requireNonNull(worker);
    }

    public record Inputs(List<Seed> seeds,List<Rule> rules,Map<StockKey,BigInteger> exactOverrides,
                         Map<String,Integer> captureDiagnostics) {
        public Inputs {
            seeds=List.copyOf(seeds);rules=List.copyOf(rules);exactOverrides=Map.copyOf(exactOverrides);
            captureDiagnostics=Map.copyOf(captureDiagnostics);
        }
    }

    @FunctionalInterface public interface Capture {Inputs take() throws Exception;}
    public record Outcome(long generation,boolean installed,RecipePriceGraph.Report report,
                          Map<String,Integer> captureDiagnostics) {}

    /**
     * Resource reload has invalidated old points. Failed scans stay unavailable.
     * A superseded worker may finish, but cannot overwrite the then-current epoch.
     */
    public CompletableFuture<Outcome> refresh(BigDecimal buyMarkup,Capture capture) {
        if(!server.isSameThread())throw new IllegalStateException("Capture must begin on the server thread");
        Objects.requireNonNull(capture);
        var generation=book.beginReload(buyMarkup);
        Inputs plan;
        try{plan=Objects.requireNonNull(capture.take());}
        catch(Exception failure){return CompletableFuture.failedFuture(failure);}
        var outcome=new CompletableFuture<Outcome>();
        try {
            CompletableFuture.supplyAsync(()->RecipePriceGraph.solve(plan.seeds(),plan.rules(),MAX_VISITS),worker)
                    .whenComplete((fresh,failure)->{
                        if(failure!=null){outcome.completeExceptionally(failure);return;}
                        try {
                            server.execute(()->{
                                try {
                                    boolean installed=book.install(generation,fresh,plan.exactOverrides());
                                    outcome.complete(new Outcome(generation.epoch(),installed,fresh,plan.captureDiagnostics()));
                                } catch(RuntimeException e){outcome.completeExceptionally(e);}
                            });
                        } catch(RuntimeException down){outcome.completeExceptionally(down);}
                    });
        } catch(RuntimeException unavailable){outcome.completeExceptionally(unavailable);}
        return outcome;
    }
}
