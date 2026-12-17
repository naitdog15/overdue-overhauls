package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-frame rail snap for OO carts: the frame position of a cart is the render lerp of its two latest tick poses, a chord. On a
 * convex rail kink (a crest) that chord dips just below the rail's block column, vanilla's {@code getPos} then finds no rail,
 * and {@code MinecartRenderer} pops between the rail-derived pose and the raw entity pose for a frame (the "vertical chain" at
 * speed on a slope). Before the entities are drawn each OO cart whose chord point has no rail is looked up again 0.1 and 0.2
 * block higher; when that finds the rail, the entity's old and current position are set to that rail point for the rest of the
 * frame (so {@code MinecartRenderer}, the chain renderer and the probe all read the same pose) and restored after the level is
 * drawn. A cart that is really off the rail (derailed, airborne) finds nothing and keeps plain entity interpolation: nothing is
 * ever glued to a rail. Foreign minecart classes are never touched. Client render thread only.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TrainFrameSnap {

    private TrainFrameSnap() {}

    /** How far above the chord point a rail is still accepted, blocks, probed in {@link #PROBES} steps. */
    private static final double[] PROBES = {0.1, 0.2};

    private record Saved(Entity entity, double x, double y, double z, double xo, double yo, double zo) {}

    private static final List<Saved> SAVED = new ArrayList<>();
    private static final Map<EntityType<?>, Boolean> OO_TYPE = new IdentityHashMap<>();

    /** Dev counter: frames on which a cart was snapped (probe reports it). */
    public static volatile long statSnaps;
    /** Dev A/B switch (set only by the pocket harness): no frame is snapped while true. */
    public static volatile boolean disabled;

    static boolean isOoCart(AbstractMinecart cart) {
        return OO_TYPE.computeIfAbsent(cart.getType(), type -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            return key != null && OverdueOverhauls.MODID.equals(key.getNamespace());
        });
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage == RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS) {
            restore();
            ClientLevel level = Minecraft.getInstance().level;
            if (level != null) snap(level, event.getPartialTick());
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            restore();
        }
    }

    /** Safety net: a render path that skips AFTER_LEVEL (shader or renderer mods) must not leave a snapped pose to the next tick. */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) restore();
    }

    private static void snap(ClientLevel level, float pt) {
        if (disabled) return;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof AbstractMinecart cart) || !isOoCart(cart)) continue;
            double x = Mth.lerp((double) pt, cart.xOld, cart.getX());
            double y = Mth.lerp((double) pt, cart.yOld, cart.getY());
            double z = Mth.lerp((double) pt, cart.zOld, cart.getZ());
            if (cart.getPos(x, y, z) != null) continue; // vanilla snaps this one itself
            Vec3 rail = null;
            for (double dy : PROBES) {
                rail = cart.getPos(x, y + dy, z);
                if (rail != null) break;
            }
            if (rail == null) continue; // genuinely off the rail: plain interpolation
            SAVED.add(new Saved(cart, cart.getX(), cart.getY(), cart.getZ(), cart.xOld, cart.yOld, cart.zOld));
            cart.setPosRaw(rail.x, rail.y, rail.z);
            cart.xOld = rail.x;
            cart.yOld = rail.y;
            cart.zOld = rail.z;
            statSnaps++;
        }
    }

    private static void restore() {
        if (SAVED.isEmpty()) return;
        for (Saved s : SAVED) {
            s.entity.setPosRaw(s.x, s.y, s.z);
            s.entity.xOld = s.xo;
            s.entity.yOld = s.yo;
            s.entity.zOld = s.zo;
        }
        SAVED.clear();
    }
}
