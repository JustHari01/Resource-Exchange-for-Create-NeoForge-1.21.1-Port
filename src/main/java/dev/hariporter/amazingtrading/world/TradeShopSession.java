/*
 * SPDX-License-Identifier: MIT
 * P1 server-side shop validation. No packets, click automation or runtime registration.
 */
package dev.hariporter.amazingtrading.world;

import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import dev.hariporter.amazingtrading.ledger.TradeMarketBook.Snapshot;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Binds stock selection to a server-created player/kiosk/current menu. The client
 * may eventually send a page token, visible row, desired count, and nothing else.
 * No supplied price, item components, account UUID, distance or dimension are trusted.
 */
public final class TradeShopSession {
    private static final int PAGE_LENGTH=36, P1_SAFE_INDEX_LIMIT=8192;
    private static final Comparator<StockKey> ORDER=Comparator.comparing(StockKey::item).thenComparing(StockKey::componentsDigest);
    private final ServerPlayer actor;
    private final BlockEntity kiosk;
    private final AbstractContainerMenu menu;
    private final ServerLevel level;
    private final TradePriceBook prices;
    private Selection prior=Selection.none();
    private long pageToken;
    private int lastPageTick=Integer.MIN_VALUE,lastBuyTick=Integer.MIN_VALUE;

    private record Selection(long token,Snapshot snapshot,long priceEpoch,List<StockKey> keys) {
        private static Selection none(){return new Selection(0,null,-1,List.of());}
    }

    public record Entry(int row,ItemStack display,long inStock,BigInteger costPerUnit) {
        public Entry {display=display.copyWithCount(1);}
        @Override public ItemStack display(){return display.copy();}
    }
    public record Page(String status,long token,int index,int pageCount,BigInteger points,List<Entry> entries) {
        public Page {entries=List.copyOf(entries);}
    }
    public record Purchase(boolean committed,String status) {}
    private record Eligible(StockKey key,ItemStack item,long stock,BigInteger cost) {}

    public TradeShopSession(ServerPlayer actor,BlockEntity kiosk,AbstractContainerMenu menu,TradePriceBook prices) {
        this.actor=Objects.requireNonNull(actor);
        this.level=actor.serverLevel();
        this.kiosk=Objects.requireNonNull(kiosk);
        this.menu=Objects.requireNonNull(menu);
        this.prices=Objects.requireNonNull(prices);
    }

    /** Not a public action. Future packet handlers must call on the server thread. */
    public Page receivePageFor(ServerPlayer actualSender,int requested) {
        requireServerThread();
        if(!valid(actualSender))return unavailable("closed_or_out_of_range");
        int now=level.getServer().getTickCount();
        if((long)now-lastPageTick<4)return unavailable("page_rate");
        lastPageTick=now;
        prior=Selection.none(); // never honor selections from a previous undisplayed page
        if(!prices.ready())return unavailable("prices_not_ready");
        TradeWorldData bank=TradeWorldData.get(level);
        if(bank.quarantined())return unavailable("save_quarantine");
        var current=bank.snapshot(level,actor.getUUID());
        var units=current.account().stock();
        // P1 conservative cap, not a silent partial index on larger worlds.
        if(units.size()>P1_SAFE_INDEX_LIMIT)return unavailable("catalog_index_not_supported");
        var sorted=units.keySet().stream().sorted(ORDER).toList();
        List<Eligible> eligible=new ArrayList<>();
        for(StockKey key:sorted) {
            ItemStack real=bank.copyPrototype(level,key);
            var price=prices.currentServerQuote(key,real);
            if(price.isEmpty())continue;
            eligible.add(new Eligible(key,real,units.get(key),price.get().unitBuy()));
        }
        int pageCount=Math.max(1,(eligible.size()+PAGE_LENGTH-1)/PAGE_LENGTH);
        if(requested<0 || requested>=pageCount)return unavailable("page_out_of_range");
        int from=requested*PAGE_LENGTH,to=Math.min(from+PAGE_LENGTH,eligible.size());
        List<StockKey> selected=new ArrayList<>(to-from);
        List<Entry> shown=new ArrayList<>(to-from);
        for(int i=from;i<to;i++) {
            Eligible e=eligible.get(i);
            selected.add(e.key());
            shown.add(new Entry(i-from,e.item(),e.stock(),e.cost()));
        }
        long token=Math.incrementExact(pageToken);
        pageToken=token;
        prior=new Selection(token,current,prices.epoch(),List.copyOf(selected));
        return new Page("ready",token,requested,pageCount,current.account().points(),shown);
    }

    /** One validated transaction; assign a new view after success or a price/stock change. */
    public Purchase receiveBuyFor(ServerPlayer actualSender,long token,int row,int quantity) {
        requireServerThread();
        if(!valid(actualSender))return new Purchase(false,"closed_or_out_of_range");
        if(prior.token()==0||prior.token()!=token||row<0||row>=prior.keys().size()||quantity<1||quantity>64)
            return new Purchase(false,"invalid_visible_selection");
        int now=level.getServer().getTickCount();
        if((long)now-lastBuyTick<2)return new Purchase(false,"buy_rate");
        lastBuyTick=now;
        TradeWorldData bank=TradeWorldData.get(level);
        if(bank.quarantined())return new Purchase(false,"save_quarantine");
        if(prices.epoch()!=prior.priceEpoch()||!bank.snapshot(level,actor.getUUID()).equals(prior.snapshot())) {
            prior=Selection.none();
            return new Purchase(false,"refresh_stock_or_price");
        }
        StockKey key=prior.keys().get(row);
        var result=TradeAuthority.buyToMainInventory(actor,key,quantity,prices);
        if(result.complete())prior=Selection.none(); // rejects replay of this successful selection token
        return new Purchase(result.complete(),result.status());
    }

    private Page unavailable(String status){return new Page(status,0,0,0,BigInteger.ZERO,List.of());}
    private boolean valid(ServerPlayer sender) {
        if(sender!=actor||actor.containerMenu!=menu||!actor.isAlive()||actor.serverLevel()!=level||kiosk.getLevel()!=level||kiosk.isRemoved())
            return false;
        var pos=kiosk.getBlockPos();
        return level.hasChunkAt(pos) && level.getBlockEntity(pos)==kiosk
                && actor.distanceToSqr(Vec3.atCenterOf(pos))<=64d;
    }

    private void requireServerThread(){
        if(!level.getServer().isSameThread())throw new IllegalStateException("The open shop belongs to the server thread");
    }
}
