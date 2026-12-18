/*
 * SPDX-License-Identifier: MIT
 * Private, unofficial NeoForge migration of Create: Amazing Trading.
 */
package dev.hariporter.amazingtrading.world;

import dev.hariporter.amazingtrading.ledger.TradeLedger;
import dev.hariporter.amazingtrading.ledger.TradeMarketBook.Snapshot;
import dev.hariporter.amazingtrading.ledger.TradeLedger.Decision;
import dev.hariporter.amazingtrading.ledger.TradeLedger.PriceQuote;
import dev.hariporter.amazingtrading.ledger.TradeLedger.Result;
import dev.hariporter.amazingtrading.ledger.TradeLedger.Status;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;

/**
 * Bridges an owner bank with actual native item slots on the server tick.
 * Only the planned owned machine and validated shop menu should call this
 * after their runtime/context checks. No packet handlers exist in this draft.
 * This is inventory rollback inside one tick, not cross-file crash durability.
 */
public final class TradeAuthority {
    private TradeAuthority() {}

    public interface PriceBook {
        Optional<PriceQuote> currentServerQuote(StockKey key,ItemStack exactPrototype);
        long epoch();
    }

    public record Outcome(boolean complete,String status) {
        private static Outcome accepted(){return new Outcome(true,"applied");}
        private static Outcome depositedWithoutCredit(){return new Outcome(true,"stocked_without_credit");}
        private static Outcome refused(String why){return new Outcome(false,why);}
        private static Outcome refused(Status why){return refused(why.name().toLowerCase(java.util.Locale.ROOT));}
    }

    private record Write(int index,ItemStack before,ItemStack after) {}

    /**
     * Process one confirmed unit from the stock shredder's actual input. Power,
     * delay and block ownership are validated by the caller on the server thread,
     * not by a client estimate. Rejected or unvalued deposits keep the item. A
     * valid deposit with its owner absent stocks the dimension, without granting points.
     */
    public static Outcome shredOne(ServerLevel level,UUID machineOwner,ItemStackHandler ownInput,
                                   int inputSlot,long stockCapacity,PriceBook pricing) {
        Objects.requireNonNull(machineOwner);
        Objects.requireNonNull(ownInput);
        Objects.requireNonNull(pricing);
        TradeWorldData bank=TradeWorldData.get(level);
        if(bank.quarantined())return Outcome.refused("save_quarantine");
        ServerPlayer owner=level.getServer().getPlayerList().getPlayer(machineOwner);
        boolean ownerPresentInDimension=owner!=null&&owner.serverLevel()==level;
        ItemStack input=ownInput.getStackInSlot(inputSlot).copy();
        if(input.isEmpty())return Outcome.refused(Status.SOURCE_SHORT);
        ItemStack proto=input.copyWithCount(1);
        StockKey key=TradeWorldData.canonicalKey(proto,level.registryAccess());
        var q=pricing.currentServerQuote(key,proto);
        if(q.isEmpty())return Outcome.refused(Status.NO_SALE_PRICE);
        Snapshot old=bank.snapshot(level,machineOwner);
        Decision d=TradeLedger.shred(old.account(),machineOwner,ownerPresentInDimension,key,1,input.getCount(),stockCapacity,q.get());
        if(d.status()!=Status.READY)return Outcome.refused(d.status());
        Result next=TradeLedger.commit(bank.snapshot(level,machineOwner).account(),d.plan(),pricing.epoch());
        if(next.status()!=Status.APPLIED)return Outcome.refused(next.status());
        if(!ItemStack.matches(ownInput.getStackInSlot(inputSlot),input))return Outcome.refused("changed_input");
        ItemStack remaining=input.getCount()==1?ItemStack.EMPTY:input.copyWithCount(input.getCount()-1);
        boolean committed=false;
        try {
            ownInput.setStackInSlot(inputSlot,remaining);
            committed=bank.persistVerifiedNext(level,old,next.account(),key,proto);
            return committed?(ownerPresentInDimension?Outcome.accepted():Outcome.depositedWithoutCredit()):Outcome.refused(Status.LEDGER_CHANGED);
        } finally {
            if(!committed)ownInput.setStackInSlot(inputSlot,input);
        }
    }

    /**
     * The server shop chooses <key> from the verified owner bank and the selected
     * menu entry. A future packet should send a menu revision and slot selection
     * only, never a quoted price, account UUID, or arbitrary ItemStack prototype.
     */
    public static Outcome buyToMainInventory(ServerPlayer actor,StockKey serverSelection,
                                            int selectedAmount,PriceBook pricing) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(serverSelection);
        Objects.requireNonNull(pricing);
        ServerLevel level=actor.serverLevel();
        TradeWorldData bank=TradeWorldData.get(level);
        if(bank.quarantined())return Outcome.refused("save_quarantine");
        UUID customer=actor.getUUID();
        ItemStack proto=bank.copyPrototype(level,serverSelection);
        if(proto.isEmpty())return Outcome.refused(Status.NO_STOCK);
        if(selectedAmount<=0 || selectedAmount>proto.getMaxStackSize())return Outcome.refused(Status.INVALID_AMOUNT);
        if(!serverSelection.equals(TradeWorldData.canonicalKey(proto,level.registryAccess())))
            return Outcome.refused("prototype_changed");
        var q=pricing.currentServerQuote(serverSelection,proto);
        if(q.isEmpty())return Outcome.refused("no_current_buyback_price");
        Inventory inv=actor.getInventory();
        List<Write> writes=planNativeInsertion(inv,proto,selectedAmount);
        if(writes.isEmpty())return Outcome.refused(Status.NO_INVENTORY_ROOM);
        Snapshot old=bank.snapshot(level,customer);
        Decision d=TradeLedger.buy(old.account(),customer,serverSelection,selectedAmount,selectedAmount,q.get());
        if(d.status()!=Status.READY)return Outcome.refused(d.status());
        Result next=TradeLedger.commit(bank.snapshot(level,customer).account(),d.plan(),pricing.epoch());
        if(next.status()!=Status.APPLIED)return Outcome.refused(next.status());
        for(Write slot:writes) if(!ItemStack.matches(inv.getItem(slot.index()),slot.before()))
            return Outcome.refused("changed_output");
        boolean committed=false;
        int effected=0;
        try {
            for(Write write:writes) {
                effected++; // Restore the current slot even if its callback throws after mutation.
                inv.setItem(write.index(),write.after().copy());
            }
            committed=bank.persistVerifiedNext(level,old,next.account(),null,null);
            if(committed)inv.setChanged();
            return committed?Outcome.accepted():Outcome.refused(Status.LEDGER_CHANGED);
        } finally {
            if(!committed && effected>0) {
                for(int i=effected-1;i>=0;i--)inv.setItem(writes.get(i).index(),writes.get(i).before().copy());
                inv.setChanged();
            }
        }
    }

    private static List<Write> planNativeInsertion(Inventory inv,ItemStack proto,int requested) {
        List<Write> result=new ArrayList<>();
        int remaining=requested;
        // Vanilla's main inventory only; never touch armor, offhand or another inventory.
        for(int phase=0;phase<2;phase++)for(int slot=0;slot<36 && remaining>0;slot++) {
            ItemStack before=inv.getItem(slot).copy();
            if(phase==0 && (before.isEmpty() || !ItemStack.isSameItemSameComponents(before,proto)))continue;
            if(phase==1 && !before.isEmpty())continue;
            int cap=Math.min(inv.getMaxStackSize(),proto.getMaxStackSize());
            int add=Math.min(remaining,Math.max(0,cap-before.getCount()));
            if(add>0) {
                result.add(new Write(slot,before,proto.copyWithCount(before.getCount()+add)));
                remaining-=add;
            }
        }
        return remaining==0?List.copyOf(result):List.of();
    }
}
