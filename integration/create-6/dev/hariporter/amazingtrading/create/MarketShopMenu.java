/*
 * SPDX-License-Identifier: MIT
 * Native menu wiring: pseudo-market cells are never actual container slots.
 */
package dev.hariporter.amazingtrading.create;

import dev.hariporter.amazingtrading.world.TradePriceBook;
import dev.hariporter.amazingtrading.world.TradeShopSession;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

public final class MarketShopMenu extends AbstractContainerMenu {
    private final ContainerLevelAccess access;
    private final TradeShopSession session;
    private final KineticShopBlock.Entity kiosk;
    private final boolean client;
    private MarketPackets.State display;

    public static boolean open(ServerPlayer actor,KineticShopBlock.Entity kiosk) {
        if(actor.serverLevel()!=kiosk.getLevel()||kiosk.isRemoved())return false;
        var pricing=AmazingTradingNeoDraft.fixturePriceBook(actor.serverLevel());
        if(pricing.isEmpty())return false;
        BlockPos spot=kiosk.getBlockPos();
        return actor.openMenu(new SimpleMenuProvider((id,inv,p)->new MarketShopMenu(id,inv,spot,kiosk,pricing.get()),
                Component.translatable("menu.amazingtradingneo.shop")),buf->buf.writeBlockPos(spot)).isPresent();
    }

    public MarketShopMenu(int id,Inventory inventory,RegistryFriendlyByteBuf data) {
        this(id,inventory,data.readBlockPos(),null,null);
    }
    private MarketShopMenu(int id,Inventory inventory,BlockPos spot,KineticShopBlock.Entity kiosk,TradePriceBook prices){
        super(AmazingTradingNeoDraft.shopMenuType(),id);
        this.kiosk=kiosk;
        this.client=inventory.player.level().isClientSide();
        this.access=kiosk==null?ContainerLevelAccess.NULL:ContainerLevelAccess.create(inventory.player.level(),spot);
        this.session=kiosk!=null && prices!=null && inventory.player instanceof ServerPlayer owner
                ?new TradeShopSession(owner,kiosk,this,prices):null;
        this.display=MarketPackets.State.receipt(id,"waiting");
        for(int row=0;row<3;row++)for(int col=0;col<9;col++)
            addSlot(new Slot(inventory,col+9+row*9,8+18*col,151+18*row));
        for(int col=0;col<9;col++)
            addSlot(new Slot(inventory,col,8+18*col,209));
    }

    @Override public boolean stillValid(Player actor) {
        return client || kiosk!=null && !kiosk.isRemoved() && stillValid(access,actor,kiosk.getBlockState().getBlock());
    }
    @Override public ItemStack quickMoveStack(Player actor,int slot) {
        return ItemStack.EMPTY;
    }

    void receive(ServerPlayer sender,MarketPackets.Request request) {
        if(client || session==null || !stillValid(sender) || sender.containerMenu!=this) return;
        if(request.operation()==MarketPackets.PAGE && request.page()>=0 && request.page()<=1024) {
            PacketDistributor.sendToPlayer(sender,MarketPackets.State.fromPage(containerId,session.receivePageFor(sender,request.page())));
        } else if(request.operation()==MarketPackets.BUY) {
            var result=session.receiveBuyFor(sender,request.token(),request.row(),request.units());
            if(result.committed())broadcastChanges();
            PacketDistributor.sendToPlayer(sender,MarketPackets.State.receipt(containerId,
                    result.committed()?"purchased_refresh":result.status()));
        }
    }

    void acceptClientState(MarketPackets.State state) {
        if(client && state.menuId()==containerId)display=state;
    }
    public MarketPackets.State display(){return display;}
}
