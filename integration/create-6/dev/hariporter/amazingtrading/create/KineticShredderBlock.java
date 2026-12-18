/*
 * SPDX-License-Identifier: MIT
 * Draft Create 6 bridge; not registered or included in P1 source compile.
 */
package dev.hariporter.amazingtrading.create;

import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.foundation.block.IBE;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

public class KineticShredderBlock extends HorizontalKineticBlock implements IBE<KineticShredderBlockEntity> {
    private final Supplier<BlockEntityType<KineticShredderBlockEntity>> type;
    public KineticShredderBlock(Properties properties,Supplier<BlockEntityType<KineticShredderBlockEntity>> type) {
        super(properties);
        this.type=Objects.requireNonNull(type);
    }

    @Override public Direction.Axis getRotationAxis(BlockState state) {
        var front=state.getValue(HORIZONTAL_FACING).getAxis();
        return front==Direction.Axis.X?Direction.Axis.Z:Direction.Axis.X;
    }
    @Override public boolean hasShaftTowards(LevelReader world,BlockPos pos,BlockState state,Direction toward) {
        return toward.getAxis()==getRotationAxis(state);
    }
    @Override public SpeedLevel getMinimumRequiredSpeedLevel(){return SpeedLevel.MEDIUM;}
    @Override public Class<KineticShredderBlockEntity> getBlockEntityClass(){return KineticShredderBlockEntity.class;}
    @Override public BlockEntityType<KineticShredderBlockEntity> getBlockEntityType(){return type.get();}

    @Override public void setPlacedBy(Level world,BlockPos pos,BlockState state,LivingEntity placer,ItemStack stack){
        super.setPlacedBy(world,pos,state,placer,stack);
        if(world instanceof ServerLevel && placer instanceof ServerPlayer player)
            withBlockEntityDo(world,pos,machine->machine.assignAtPlacement(player.getUUID()));
    }
}
