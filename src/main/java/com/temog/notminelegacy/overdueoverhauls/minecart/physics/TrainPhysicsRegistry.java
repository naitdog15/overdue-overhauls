package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Static registry of {@link TrainPhysicsProfile} instances.
 * <p>
 * Provides three built-in profiles ({@code default}, {@code freight},
 * {@code passenger}) and supports loading custom profiles from
 * JSON objects (future: datapack).
 */
public final class TrainPhysicsRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().create();

    private static final Map<String, TrainPhysicsProfile> PROFILES = new HashMap<>();

    /** Profile ID used when none is specified on a train. */
    public static final String DEFAULT_PROFILE_ID = "default";

    static {
        registerBuiltins();
    }

    private TrainPhysicsRegistry() {}

    // ── Queries ────────────────────────────────────────────────────────

    /** Get a profile by ID.  Falls back to "default" if not found. */
    public static TrainPhysicsProfile get(String id) {
        TrainPhysicsProfile p = PROFILES.get(id);
        if (p != null) return p;
        LOGGER.warn("[OO Physics] Unknown profile '{}', falling back to default", id);
        return PROFILES.get(DEFAULT_PROFILE_ID);
    }

    /** Returns an unmodifiable view of all registered profiles. */
    public static Map<String, TrainPhysicsProfile> all() {
        return Collections.unmodifiableMap(PROFILES);
    }

    // ── Registration ───────────────────────────────────────────────────

    public static void register(TrainPhysicsProfile profile) {
        PROFILES.put(profile.id(), profile);
    }

    // ── Built-in profiles ──────────────────────────────────────────────

    private static void registerBuiltins() {
        // Default — matches existing OO behavior
        register(TrainPhysicsProfile.builder("default")
                .vCapBaseBps(36.0)
                .vCapPoweredBps(48.0)
                .aCapUpBps2(16.0)
                .aCapDownBps2(32.0)
                .jerkCapBps3(0)
                .gamma(0)
                .build());

        // Freight — slower, heavier feel
        register(TrainPhysicsProfile.builder("freight")
                .vCapBaseBps(28.0)
                .vCapPoweredBps(40.0)
                .aCapUpBps2(10.0)
                .aCapDownBps2(24.0)
                .jerkCapBps3(40.0)
                .gamma(0.5)
                .resistanceMultiplier(1.4)
                .gradeMultiplier(1.3)
                .brakeMultiplier(1.2)
                .tractionMultiplier(1.3)
                .maxPowerBps(28.0)
                .build());

        // Passenger — quicker, smoother
        register(TrainPhysicsProfile.builder("passenger")
                .vCapBaseBps(42.0)
                .vCapPoweredBps(56.0)
                .aCapUpBps2(20.0)
                .aCapDownBps2(40.0)
                .jerkCapBps3(60.0)
                .gamma(0.3)
                .resistanceMultiplier(0.8)
                .gradeMultiplier(0.8)
                .tractionMultiplier(1.1)
                .maxPowerBps(40.0)
                .build());
    }

    // ── JSON loading (for future datapack support) ─────────────────────

    /**
     * Load a profile from a JSON object (e.g. from a datapack).
     * Missing fields fall back to the "default" profile values.
     */
    public static TrainPhysicsProfile loadFromJson(String id, JsonObject json) {
        TrainPhysicsProfile def = get(DEFAULT_PROFILE_ID);
        TrainPhysicsProfile.Builder b = TrainPhysicsProfile.builder(id);

        b.vCapBaseBps(getOr(json, "vCapBaseBps", def.vCapBaseBps()));
        b.vCapPoweredBps(getOr(json, "vCapPoweredBps", def.vCapPoweredBps()));
        b.aCapUpBps2(getOr(json, "aCapUpBps2", def.aCapUpBps2()));
        b.aCapDownBps2(getOr(json, "aCapDownBps2", def.aCapDownBps2()));
        b.jerkCapBps3(getOr(json, "jerkCapBps3", def.jerkCapBps3()));
        b.gamma(getOr(json, "gamma", def.gamma()));
        b.c0(getOr(json, "c0", def.c0()));
        b.c1(getOr(json, "c1", def.c1()));
        b.c2(getOr(json, "c2", def.c2()));
        b.curveK(getOr(json, "curveK", def.curveK()));
        b.resistanceMultiplier(getOr(json, "resistanceMultiplier", def.resistanceMultiplier()));
        b.tractionMultiplier(getOr(json, "tractionMultiplier", def.tractionMultiplier()));
        b.maxPowerBps(getOr(json, "maxPowerBps", def.maxPowerBps()));
        b.maxTractiveForce(getOr(json, "maxTractiveForce", def.maxTractiveForce()));
        b.adhesionMu(getOr(json, "adhesionMu", def.adhesionMu()));
        b.brakeMultiplier(getOr(json, "brakeMultiplier", def.brakeMultiplier()));
        b.brakeCoeff(getOr(json, "brakeCoeff", def.brakeCoeff()));
        b.slack(getOr(json, "slack", def.slack()));
        b.stiffnessK(getOr(json, "stiffnessK", def.stiffnessK()));
        b.dampingC(getOr(json, "dampingC", def.dampingC()));
        b.maxDraftForce(getOr(json, "maxDraftForce", def.maxDraftForce()));
        b.maxBuffForce(getOr(json, "maxBuffForce", def.maxBuffForce()));
        b.globalMaxCapBps(getOr(json, "globalMaxCapBps", def.globalMaxCapBps()));

        TrainPhysicsProfile profile = b.build();
        register(profile);
        LOGGER.info("[OO Physics] Loaded profile '{}' from JSON", id);
        return profile;
    }

    private static double getOr(JsonObject json, String key, double fallback) {
        return json.has(key) ? json.get(key).getAsDouble() : fallback;
    }
}
