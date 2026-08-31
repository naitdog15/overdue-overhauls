package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.block.GlowTorchBlock;
import com.temog.notminelegacy.overdueoverhauls.block.GlowWallTorchBlock;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class OOBlocks {

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, OverdueOverhauls.MODID);
    public static final DeferredRegister<Item> BLOCK_ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, OverdueOverhauls.MODID);

    // ── Glow Torch ──────────────────────────────────────────────────────

    public static final RegistryObject<Block> GLOW_TORCH = BLOCKS.register("glow_torch",
            () -> new GlowTorchBlock(BlockBehaviour.Properties.of()
                    .noCollission()
                    .instabreak()
                    .lightLevel(state -> 12)
                    .sound(SoundType.WOOD)
                    .pushReaction(PushReaction.DESTROY),
                    ParticleTypes.GLOW));

    public static final RegistryObject<Block> GLOW_WALL_TORCH = BLOCKS.register("glow_wall_torch",
            () -> new GlowWallTorchBlock(BlockBehaviour.Properties.of()
                    .noCollission()
                    .instabreak()
                    .lightLevel(state -> 12)
                    .sound(SoundType.WOOD)
                    .pushReaction(PushReaction.DESTROY)
                    .dropsLike(GLOW_TORCH.get()),
                    ParticleTypes.GLOW));

    public static final RegistryObject<Item> GLOW_TORCH_ITEM = BLOCK_ITEMS.register("glow_torch",
            () -> new StandingAndWallBlockItem(
                    GLOW_TORCH.get(), GLOW_WALL_TORCH.get(),
                    new Item.Properties(), net.minecraft.core.Direction.DOWN));

    // ─────────────────────────────────────────────────────────────────────

    public static void register(IEventBus bus) {
        BLOCKS.register(bus);
        BLOCK_ITEMS.register(bus);
    }

    private OOBlocks() {}
}
