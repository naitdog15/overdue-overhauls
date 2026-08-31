package com.temog.notminelegacy.overdueoverhauls.compat;

import java.util.Optional;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.Item;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Optional compatibility layer for the Supplementaries mod.
 * <p>
 * All lookups are done lazily via registry after mod init completes — no
 * compile-time dependency on Supplementaries classes.  If the mod is absent
 * every helper returns {@code Optional.empty()} and {@link #isLoaded()} is
 * {@code false}.
 */
public final class SupplementariesCompat {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String MOD_ID = "supplementaries";

    // Lazy-init: null = not yet checked, empty = checked and missing
    private static Boolean loaded;
    private static Item soapItem;
    private static SoundEvent soapWashSound;
    private static ParticleType<?> sudsParticle;
    private static boolean resolved;

    private SupplementariesCompat() {}

    // ── Mod presence ───────────────────────────────────────────────────

    /** Returns {@code true} if Supplementaries is installed and active. */
    public static boolean isLoaded() {
        if (loaded == null) {
            loaded = ModList.get().isLoaded(MOD_ID);
            if (loaded) {
                LOGGER.info("[OverdueOverhauls] Supplementaries detected — soap compat enabled");
            }
        }
        return loaded;
    }

    // ── Lazy registry lookups ──────────────────────────────────────────

    private static void resolve() {
        if (resolved) return;
        resolved = true;

        ResourceLocation soapId = new ResourceLocation(MOD_ID, "soap");
        soapItem = ForgeRegistries.ITEMS.getValue(soapId);
        if (soapItem == null || soapItem == net.minecraft.world.item.Items.AIR) {
            soapItem = null;
            LOGGER.warn("[OverdueOverhauls] Could not find supplementaries:soap item in registry");
        }

        ResourceLocation soundId = new ResourceLocation(MOD_ID, "item.soap.wash");
        soapWashSound = ForgeRegistries.SOUND_EVENTS.getValue(soundId);
        if (soapWashSound == null) {
            LOGGER.warn("[OverdueOverhauls] Could not find supplementaries:item.soap.wash sound event");
        }

        ResourceLocation sudsId = new ResourceLocation(MOD_ID, "suds");
        sudsParticle = ForgeRegistries.PARTICLE_TYPES.getValue(sudsId);
        if (sudsParticle == null) {
            LOGGER.warn("[OverdueOverhauls] Could not find supplementaries:suds particle type");
        }
    }

    /** Returns the Supplementaries soap item, or empty if unavailable. */
    public static Optional<Item> getSoapItem() {
        if (!isLoaded()) return Optional.empty();
        resolve();
        return Optional.ofNullable(soapItem);
    }

    /** Returns the soap wash sound event, or empty if unavailable. */
    public static Optional<SoundEvent> getSoapWashSound() {
        if (!isLoaded()) return Optional.empty();
        resolve();
        return Optional.ofNullable(soapWashSound);
    }

    /**
     * Returns the Supplementaries suds particle type, or empty if unavailable.
     * This is the bubble particle used during soap cleaning effects.
     */
    @SuppressWarnings("unchecked")
    public static Optional<ParticleOptions> getSudsParticle() {
        if (!isLoaded()) return Optional.empty();
        resolve();
        // SimpleParticleType implements ParticleOptions, safe to cast
        return Optional.ofNullable((ParticleOptions) sudsParticle);
    }

    /**
     * Checks whether the given item stack is a Supplementaries soap item.
     * Safe to call even if Supplementaries is not loaded (returns {@code false}).
     */
    public static boolean isSoap(net.minecraft.world.item.ItemStack stack) {
        return getSoapItem().map(soap -> stack.getItem() == soap).orElse(false);
    }
}
