package com.kurt501.grid

import android.content.Context

data class KurtGridConfig(
    val slotCount: Int = 10,
    val batchLimit: Int = 0,
    val cycleEvery: Int = 10,
    val cycleBreakMinutes: Int = 13,
    val openDelayMs: Int = 900,
    val startDelayMs: Int = 900,
    val linkDelayMs: Int = 3200,
    val followDelayMs: Int = 4200,
    val verifyDelayMs: Int = 3800,
    val cooldownDelayMs: Int = 2800,
    val staggerStartMs: Int = 1200
) {
    companion object {
        private const val PREF_NAME = "kurt501_grid_prefs"
        const val MIN_SLOTS = 2
        const val MAX_SLOTS = 20

        fun load(context: Context): KurtGridConfig {
            val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val def = KurtGridConfig()
            return KurtGridConfig(
                slotCount = p.getInt("slotCount", def.slotCount).coerceIn(MIN_SLOTS, MAX_SLOTS),
                batchLimit = p.getInt("batchLimit", def.batchLimit).coerceIn(0, 5000),
                cycleEvery = p.getInt("cycleEvery", def.cycleEvery).coerceIn(1, 200),
                cycleBreakMinutes = p.getInt("cycleBreakMinutes", def.cycleBreakMinutes).coerceIn(1, 120),
                openDelayMs = p.getInt("openDelayMs", def.openDelayMs).coerceIn(300, 15000),
                startDelayMs = p.getInt("startDelayMs", def.startDelayMs).coerceIn(300, 15000),
                linkDelayMs = p.getInt("linkDelayMs", def.linkDelayMs).coerceIn(800, 20000),
                followDelayMs = p.getInt("followDelayMs", def.followDelayMs).coerceIn(1000, 30000),
                verifyDelayMs = p.getInt("verifyDelayMs", def.verifyDelayMs).coerceIn(800, 20000),
                cooldownDelayMs = p.getInt("cooldownDelayMs", def.cooldownDelayMs).coerceIn(500, 20000),
                staggerStartMs = p.getInt("staggerStartMs", def.staggerStartMs).coerceIn(300, 5000)
            )
        }

        fun save(context: Context, cfg: KurtGridConfig) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                .putInt("slotCount", cfg.slotCount.coerceIn(MIN_SLOTS, MAX_SLOTS))
                .putInt("batchLimit", cfg.batchLimit.coerceIn(0, 5000))
                .putInt("cycleEvery", cfg.cycleEvery.coerceIn(1, 200))
                .putInt("cycleBreakMinutes", cfg.cycleBreakMinutes.coerceIn(1, 120))
                .putInt("openDelayMs", cfg.openDelayMs.coerceIn(300, 15000))
                .putInt("startDelayMs", cfg.startDelayMs.coerceIn(300, 15000))
                .putInt("linkDelayMs", cfg.linkDelayMs.coerceIn(800, 20000))
                .putInt("followDelayMs", cfg.followDelayMs.coerceIn(1000, 30000))
                .putInt("verifyDelayMs", cfg.verifyDelayMs.coerceIn(800, 20000))
                .putInt("cooldownDelayMs", cfg.cooldownDelayMs.coerceIn(500, 20000))
                .putInt("staggerStartMs", cfg.staggerStartMs.coerceIn(300, 5000))
                .apply()
        }
    }
}
