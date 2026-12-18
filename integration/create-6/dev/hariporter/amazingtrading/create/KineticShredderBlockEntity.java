/*
 * SPDX-License-Identifier: MIT
 * Draft Create 6 bridge; not registered or included in P1 source compile.
 */
package dev.hariporter.amazingtrading.create;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.belt.behaviour.DirectBeltInputBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import dev.hariporter.amazingtrading.world.TradeAuthority;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

/** Real Create torque and inventory hooks; a validated menu and recipe price service remain to be wired. */
public class KineticShredderBlockEntity extends KineticBlockEntity {
    private static final int INPUT=0;
    private static final int REFUSE_RETRY_TICKS=20;
    private final Function<ServerLevel,Optional<Settings>> settings;
    private UUID owner;
    private int work;
    private int retryAt;
    private ItemStack activePrototype=ItemStack.EMPTY;

    public record Settings(int workPerItem,double rpmDivisor,long maximumUnitsPerVariant,TradeAuthority.PriceBook priceBook) {
        public Settings {
            if(workPerItem<1 || !Double.isFinite(rpmDivisor) || rpmDivisor<1 || rpmDivisor>1024
                    ||maximumUnitsPerVariant<1)throw new IllegalArgumentException("Invalid shredded item settings");
            Objects.requireNonNull(priceBook);
        }
    }

    public KineticShredderBlockEntity(BlockEntityType<?> type,BlockPos pos,BlockState state,
                                     Function<ServerLevel,Optional<Settings>> settings) {
        super(type,pos,state);
        this.settings=Objects.requireNonNull(settings);
    }

    final ItemStackHandler input=new ItemStackHandler(1) {
        @Override protected void onContentsChanged(int slot) {
            ItemStack stack=getStackInSlot(INPUT);
            if(stack.isEmpty()||!ItemStack.isSameItemSameComponents(activePrototype,stack)) {
                work=0;
                retryAt=0;
                activePrototype=stack.isEmpty()?ItemStack.EMPTY:stack.copyWithCount(1);
            }
            setChanged();
        }
    };
    private final IItemHandler automation=new IItemHandler() {
        @Override public int getSlots(){return input.getSlots();}
        @Override public ItemStack getStackInSlot(int slot){return input.getStackInSlot(slot).copy();}
        @Override public ItemStack insertItem(int slot,ItemStack stack,boolean simulate){
            if(!(level instanceof ServerLevel s)||!s.getServer().isSameThread()||owner==null)return stack;
            return input.insertItem(slot,stack,simulate);
        }
        @Override public ItemStack extractItem(int slot,int amount,boolean simulate){return ItemStack.EMPTY;}
        @Override public int getSlotLimit(int slot){return input.getSlotLimit(slot);}
        @Override public boolean isItemValid(int slot,ItemStack stack){return slot==INPUT&&!stack.isEmpty();}
    };
    public static void registerCapability(RegisterCapabilitiesEvent event,BlockEntityType<KineticShredderBlockEntity> type){
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK,type,(be,side)->be.automation);
    }

    void assignAtPlacement(UUID player) {
        if(owner==null && level instanceof ServerLevel server && server.getServer().isSameThread()) {
            owner=Objects.requireNonNull(player);
            setChanged();
        }
    }

    @Override public void addBehaviours(List<BlockEntityBehaviour> list){
        super.addBehaviours(list);
        list.add(new DirectBeltInputBehaviour(this));
    }

    @Override public void tick() {
        super.tick();
        if(!(level instanceof ServerLevel server)||owner==null||input.getStackInSlot(INPUT).isEmpty()) return;
        float rpm=getSpeed();
        if(!Float.isFinite(rpm)||rpm==0||isOverStressed()||!isSpeedRequirementFulfilled())return;
        if(retryAt>0){retryAt--;return;}
        var configuration=settings.apply(server);
        if(configuration.isEmpty())return; // no fallback prices or unverified deposit
        Settings s=configuration.get();
        work=Math.min(s.workPerItem(),(int)Math.min(Integer.MAX_VALUE,
                (long)work+Math.max(1,Math.min(512,(int)(Math.abs(rpm)/s.rpmDivisor())))));
        setChanged();
        if(work<s.workPerItem())return;
        TradeAuthority.Outcome r=TradeAuthority.shredOne(server,owner,input,INPUT,s.maximumUnitsPerVariant(),s.priceBook());
        if(r.complete()) {
            work=0;
            setChanged();
            sendData();
        } else {
            // Preserve the stack and the earned work; wait rather than hitting the ledger each tick.
            retryAt=REFUSE_RETRY_TICKS;
            work=s.workPerItem();
        }
    }

    @Override protected void write(CompoundTag out,HolderLookup.Provider registries,boolean clientPacket) {
        super.write(out,registries,clientPacket);
        if(clientPacket)return; // no owner or input disclosure in public block sync
        if(owner!=null)out.putUUID("Owner",owner);
        out.putInt("Work",work);
        out.put("Deposit",input.serializeNBT(registries));
    }
    @Override protected void read(CompoundTag in,HolderLookup.Provider registries,boolean clientPacket) {
        super.read(in,registries,clientPacket);
        if(clientPacket)return;
        owner=in.hasUUID("Owner")?in.getUUID("Owner"):null;
        input.deserializeNBT(registries,in.getCompound("Deposit"));
        ItemStack stack=input.getStackInSlot(INPUT);
        activePrototype=stack.isEmpty()?ItemStack.EMPTY:stack.copyWithCount(1);
        work=stack.isEmpty()?0:Math.max(0,in.getInt("Work"));
        retryAt=0;
    }
    @Override public void invalidate() {
        super.invalidate();
        invalidateCapabilities();
    }
    @Override public void destroy() {
        super.destroy();
        if(!(level instanceof ServerLevel server))return;
        ItemStack remainder=input.getStackInSlot(INPUT).copy();
        if(!remainder.isEmpty()) {
            input.setStackInSlot(INPUT,ItemStack.EMPTY);
            Block.popResource(server,worldPosition,remainder);
        }
    }
}
