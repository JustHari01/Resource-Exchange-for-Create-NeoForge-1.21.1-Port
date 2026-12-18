/*
 * SPDX-License-Identifier: MIT
 * Bounded, server-authoritative shop messages; no user account or external network.
 */
package dev.hariporter.amazingtrading.create;

import dev.hariporter.amazingtrading.world.TradeShopSession;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

public final class MarketPackets {
    public static final int PAGE=1, BUY=2;
    public static final int ROWS=36;
    private MarketPackets(){}

    public record Request(int menuId,int operation,int page,long token,int row,int units) implements CustomPacketPayload {
        static final Type<Request> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(AmazingTradingNeoDraft.MOD_ID,"shop_action"));
        static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC=new StreamCodec<>() {
            @Override public Request decode(RegistryFriendlyByteBuf in) {
                return new Request(in.readVarInt(),in.readUnsignedByte(),in.readVarInt(),in.readVarLong(),in.readVarInt(),in.readVarInt());
            }
            @Override public void encode(RegistryFriendlyByteBuf out,Request r) {
                out.writeVarInt(r.menuId());out.writeByte(r.operation());out.writeVarInt(r.page());
                out.writeVarLong(r.token());out.writeVarInt(r.row());out.writeVarInt(r.units());
            }
        };
        @Override public Type<Request> type(){return TYPE;}
    }

    public record Row(ItemStack preview,long quantity,String rp) {
        public Row {preview=preview.copyWithCount(1);}
        @Override public ItemStack preview(){return preview.copy();}
    }

    public record State(int menuId,String status,long token,int page,int pages,String wallet,List<Row> contents) implements CustomPacketPayload {
        static final Type<State> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(AmazingTradingNeoDraft.MOD_ID,"shop_state"));
        static final StreamCodec<RegistryFriendlyByteBuf,State> CODEC=new StreamCodec<>() {
            @Override public State decode(RegistryFriendlyByteBuf in) {
                int id=in.readVarInt();String status=in.readUtf(96);long token=in.readVarLong();
                int page=in.readVarInt(),pages=in.readVarInt();
                String wallet=in.readUtf(4096);int count=in.readVarInt();
                if(count<0||count>ROWS)throw new IllegalArgumentException("Invalid marketplace page row count");
                var rows=new ArrayList<Row>(count);
                for(int i=0;i<count;i++)rows.add(new Row(ItemStack.STREAM_CODEC.decode(in),in.readVarLong(),in.readUtf(4096)));
                return new State(id,status,token,page,pages,wallet,rows);
            }
            @Override public void encode(RegistryFriendlyByteBuf out,State s) {
                out.writeVarInt(s.menuId());out.writeUtf(s.status(),96);out.writeVarLong(s.token());
                out.writeVarInt(s.page());out.writeVarInt(s.pages());out.writeUtf(s.wallet(),4096);
                out.writeVarInt(s.contents().size());
                for(Row r:s.contents()) {
                    ItemStack.STREAM_CODEC.encode(out,r.preview());
                    out.writeVarLong(r.quantity());out.writeUtf(r.rp(),4096);
                }
            }
        };
        public State {
            contents=List.copyOf(contents);
            if(contents.size()>ROWS)throw new IllegalArgumentException("Invalid marketplace page row count");
        }
        @Override public Type<State> type(){return TYPE;}
        static State fromPage(int menuId,TradeShopSession.Page view) {
            var rows=view.entries().stream().map(e->new Row(e.display(),e.inStock(),e.costPerUnit().toString())).toList();
            return new State(menuId,view.status(),view.token(),view.index(),view.pageCount(),view.points().toString(),rows);
        }
        static State receipt(int menuId,String status) {return new State(menuId,status,0,0,0,"",List.of());}
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var registration=event.registrar("amazingtradingneo-1");
        registration.playToServer(Request.TYPE,Request.CODEC,(request,context)->{
            context.enqueueWork(()->{
                if(context.player() instanceof ServerPlayer player && player.containerMenu instanceof MarketShopMenu market
                        && market.containerId==request.menuId())market.receive(player,request);
            });
        });
        registration.playToClient(State.TYPE,State.CODEC,(state,context)->{
            context.enqueueWork(()->{
                if(context.player().containerMenu instanceof MarketShopMenu market && market.containerId==state.menuId())
                    market.acceptClientState(state);
            });
        });
    }

    public static void askPage(int menuId,int page) {
        PacketDistributor.sendToServer(new Request(menuId,PAGE,page,0,0,0));
    }
    public static void buy(int menuId,long token,int row,int amount) {
        PacketDistributor.sendToServer(new Request(menuId,BUY,0,token,row,amount));
    }
}
