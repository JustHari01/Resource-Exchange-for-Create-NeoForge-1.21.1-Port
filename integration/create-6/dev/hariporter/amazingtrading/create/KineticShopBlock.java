/*
 * SPDX-License-Identifier: MIT
 * Draft Create 6 bridge; not registered or included in P1 source compile.
 */
package dev.hariporter.amazingtrading.create;

import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.simpleRelays.ICogWheel;
import com.simibubi.create.foundation.block.IBE;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/** The released shop opens without power; drive direction is retained, no new paywall/requirement. */
public class KineticShopBlock extends HorizontalKineticBlock implements IBE<KineticShopBlock.Entity>,ICogWheel {
    private final Supplier<BlockEntityType<Entity>> type;
    private final MenuOpener openVerifiedMenu;
    public KineticShopBlock(Properties props,Supplier<BlockEntityType<Entity>> type,MenuOpener openVerifiedMenu) {
        super(props);
        this.type=Objects.requireNonNull(type);
        this.openVerifiedMenu=Objects.requireNonNull(openVerifiedMenu);
    }
    @Override public Direction.Axis getRotationAxis(BlockState state){return state.getValue(HORIZONTAL_FACING).getAxis();}
    @Override public boolean hasShaftTowards(LevelReader world,BlockPos pos,BlockState state,Direction face){
        return face.getOpposite()==state.getValue(HORIZONTAL_FACING);
    }
    @Override public Class<Entity> getBlockEntityClass(){return Entity.class;}
    @Override public BlockEntityType<Entity> getBlockEntityType(){return type.get();}
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit) {
        if(level.isClientSide)return InteractionResult.SUCCESS;
        Entity shop=getBlockEntity(level,pos);
        if(shop!=null && player instanceof ServerPlayer realPlayer && openVerifiedMenu.open(realPlayer,shop))
            return InteractionResult.CONSUME;
        return InteractionResult.PASS;
    }
    @FunctionalInterface public interface MenuOpener {boolean open(ServerPlayer player,Entity shop);}
    public static class Entity extends KineticBlockEntity {
        public Entity(BlockEntityType<?> type,BlockPos pos,BlockState state){super(type,pos,state);}
    }
}
