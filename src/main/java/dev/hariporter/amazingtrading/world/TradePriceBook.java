/*
 * SPDX-License-Identifier: MIT
 * Read-only server-price facade for an immutable snapshot of the migrated recipe graph.
 */
package dev.hariporter.amazingtrading.world;

import dev.hariporter.amazingtrading.ledger.TradeLedger.PriceQuote;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Report;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

/**
 * One price book per running MinecraftServer. The graph may derive on an immutable
 * worker snapshot; begin, install, and trade must run on the server tick thread.
 * While a new authoritative resource reload is pending/failed, no price is served.
 */
public final class TradePriceBook implements TradeAuthority.PriceBook {
    private final MinecraftServer server;
    private Generation generation=new Generation(0,BigDecimal.valueOf(2));
    private Map<StockKey,BigInteger> overrides=Map.of();
    private Report broadcast;

    public TradePriceBook(MinecraftServer server){this.server=Objects.requireNonNull(server);}

    /** Opaque identity, handed to derivation worker and matched by identity when it returns. */
    public static final class Generation {
        private final long epoch;
        private final BigDecimal markup;
        private Generation(long epoch,BigDecimal markup){this.epoch=epoch;this.markup=markup;}
        public long epoch(){return epoch;}
    }

    public Generation beginReload(BigDecimal markup) {
        requireServerThread();
        long next=Math.incrementExact(generation.epoch());
        new PriceQuote(next,BigInteger.ONE,markup); // exact existing buy-markup validation
        generation=new Generation(next,markup);
        broadcast=null;
        overrides=Map.of();
        return generation;
    }

    /** Zero exact override explicitly disables a component-specific option. */
    public boolean install(Generation witnessed,Report derived,Map<StockKey,BigInteger> exactOverrides) {
        requireServerThread();
        Objects.requireNonNull(derived);
        if(witnessed!=generation || broadcast!=null || !derived.publishable())return false;
        Map<StockKey,BigInteger> checked=Map.copyOf(exactOverrides);
        if(checked.size()>100_000 || checked.values().stream().anyMatch(n->n.signum()<0||n.bitLength()>4096))
            return false;
        overrides=checked;
        broadcast=derived;
        return true;
    }

    @Override public long epoch() {
        requireServerThread();
        return generation.epoch();
    }

    public boolean ready() {
        requireServerThread();
        return broadcast!=null;
    }

    @Override public Optional<PriceQuote> currentServerQuote(StockKey key,ItemStack exactPrototype) {
        requireServerThread();
        Objects.requireNonNull(key);
        if(broadcast==null || exactPrototype.isEmpty()
                || !key.item().equals(BuiltInRegistries.ITEM.getKey(exactPrototype.getItem()).toString()))
            return Optional.empty();
        BigInteger value=overrides.get(key);
        if(value==null) {
            var base=broadcast.sellQuotes().get(key.item());
            if(base==null)return Optional.empty();
            value=base.points();
        }
        if(value.signum()<=0)return Optional.empty(); // explicit scope or unknown price stays locked
        return Optional.of(new PriceQuote(generation.epoch,value,generation.markup));
    }

    private void requireServerThread() {
        if(!server.isSameThread())throw new IllegalStateException("Trade price state belongs to the server tick loop");
    }
}
