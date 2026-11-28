package com.luminos;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/**
 * Dev-only: with -Dluminos.autotest=PackA,PackB the client waits for a world, selects each pack in turn,
 * saves a screenshot per pack (screenshots/ in the run dir) and then quits. Does nothing otherwise.
 */
public class LuminosAutotest {
	private static int tick;
	private static long fpsSum, fpsN, fpsMax;

	public static void registerIfRequested() {
		String prop = System.getProperty("luminos.autotest");
		if (prop == null) return;
		String[] packs = prop.split(",");
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (mc.level == null || mc.player == null) return;
			tick++;
			if (System.getProperty("luminos.autotest.nocull") != null) mc.smartCull = false;
			// dev: -Dluminos.autotest.walk=1 holds the forward key (real walking, so view bobbing is active)
			if (System.getProperty("luminos.autotest.walk") != null) mc.options.keyUp.setDown(tick > Integer.getInteger("luminos.autotest.walkstart", 140));
			if (System.getProperty("luminos.autotest.sneak") != null) mc.options.keyShift.setDown(tick > Integer.getInteger("luminos.autotest.walkstart", 140) - 5);   // dev: sneak-walk, 0.066 block per tick (a frame of the real game at ~40 fps)
			if (System.getProperty("luminos.autotest.walk") != null && tick > 140 && tick % 20 == 0) com.mojang.logging.LogUtils.getLogger().info("Luminos walk: tick={} pos={} walkDist={} inWater={}", tick, mc.player.position(), mc.player.moveDist, mc.player.isInWater());
			int step = (tick - 100) / 200;          // 200 ticks per pack: select, settle, grab
			int phase = (tick - 100) % 200;
			if (tick < 100) return;
			// -Dluminos.autotest.spin=DEG: turn the camera DEG degrees every tick after the first pack was selected (visibility-pop checks)
			float spin = Float.parseFloat(System.getProperty("luminos.autotest.spin", "0"));
			if (spin != 0f && tick > 120) mc.player.setYRot(mc.player.getYRot() + spin);
			if (step >= packs.length) {
				if (phase == 0) mc.stop();
				return;
			}
			if (phase == 0) {
				// optional: -Dluminos.autotest.cmds="time set 1000;gamerule advance_time false" run once before the first pack
				String cmds = System.getProperty("luminos.autotest.cmds");
				if (cmds != null && step == 0) for (String cmd : cmds.split(";")) mc.player.connection.sendCommand(cmd.trim().replace("__", "\0").replace('_', ' ').replace('\0', '_'));
				if (step == 0 || !packs[step].equals(packs[step - 1])) LuminosClient.select(packs[step]); // same name twice in a row = no reload (time-vs-reload tests)
			}
			// mc.getFps() sampled every tick from 100 to 199; it is noisy when the machine is shared, so log mean and max
			if (phase >= 100) { fpsSum += mc.getFps(); fpsN++; fpsMax = Math.max(fpsMax, mc.getFps()); }
			if (phase == 199) { com.mojang.logging.LogUtils.getLogger().info("Luminos fps [{}]: mean {} max {}", packs[step], fpsSum / fpsN, fpsMax); fpsSum = fpsN = fpsMax = 0; }
			if (phase == 150) Screenshot.grab(mc, false);
			// -Dluminos.autotest.burst=N: N extra shots every -Dluminos.autotest.gap ticks (default 6); the player is nudged
			// sideways before each unless -Dluminos.autotest.nudge=false (static-scene flicker checks).
			int burst = Integer.getInteger("luminos.autotest.burst", 0);
			int gap = Integer.getInteger("luminos.autotest.gap", 6);
			boolean nudge = !"false".equals(System.getProperty("luminos.autotest.nudge"));
			if (burst > 0 && phase > 150 && phase <= 150 + gap * burst && (phase - 150) % gap == 0 && nudge) {
				mc.player.connection.sendCommand("tp @s ~" + System.getProperty("luminos.autotest.nudgeamt", "0.08") + " ~ ~");
			}
			int off = nudge ? 3 : 0;
			if (burst > 0 && phase > 150 + off && phase <= 150 + off + gap * burst && (phase - 150 - off) % gap == 0) Screenshot.grab(mc, false);
		});
	}
}
