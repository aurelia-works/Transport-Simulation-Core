package org.mtr.core.data;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;
import org.mtr.core.tool.Angle;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A path section on a rail that can't accelerate (a siding, platform or turnback) takes the speed of the nearest rail that can.
 * The search used to wrap to the end of the path when it looked before the first section.
 */
public class PathDataRailSpeedTests {

	private static final long DEFAULT_SPEED = TransportMode.TRAIN.defaultSpeedKilometersPerHour;

	@Test
	public void firstSectionDoesNotTakeTheSpeedFromTheEndOfThePath() {
		// siding (can't accelerate), then 40, 80 and a 300 km/h runway at the end
		final ObjectArrayList<PathData> path = writeSpeeds(new boolean[]{false, true, true, true}, new long[]{20, 40, 80, 300});
		assertEquals(40, path.get(0).getSpeedLimitKilometersPerHour());
	}

	@Test
	public void speedComesFromTheNearestRailThatCanAccelerate() {
		final Random random = new Random(20261130);
		for (int i = 0; i < 2000; i++) {
			final int size = 1 + random.nextInt(8);
			final boolean[] canAccelerate = new boolean[size];
			final long[] speeds = new long[size];
			for (int j = 0; j < size; j++) {
				canAccelerate[j] = random.nextInt(3) > 0;
				speeds[j] = 1 + random.nextInt(300);
			}

			final ObjectArrayList<PathData> path = writeSpeeds(canAccelerate, speeds);
			for (int j = 0; j < size; j++) {
				assertEquals(expectedSpeed(canAccelerate, speeds, j), path.get(j).getSpeedLimitKilometersPerHour(), String.format("path %s, section %s", i, j));
			}
		}
	}

	/**
	 * The nearest section by index whose rail can accelerate, looking before then after at each distance, or the default speed if there is none.
	 */
	private static long expectedSpeed(boolean[] canAccelerate, long[] speeds, int index) {
		for (int offset = 0; offset < canAccelerate.length; offset++) {
			final int before = index - offset;
			if (before >= 0 && canAccelerate[before]) {
				return speeds[before];
			}
			final int after = index + offset;
			if (after < canAccelerate.length && canAccelerate[after]) {
				return speeds[after];
			}
		}
		return DEFAULT_SPEED;
	}

	private static ObjectArrayList<PathData> writeSpeeds(boolean[] canAccelerate, long[] speeds) {
		final ClientData data = new ClientData();
		final ObjectArrayList<PathData> path = new ObjectArrayList<>();
		for (int i = 0; i < canAccelerate.length; i++) {
			final Position start = new Position(i * 10, 0, 0);
			final Position end = new Position(i * 10 + 10, 0, 0);
			final Rail rail = Rail.newRail(start, Angle.E, end, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), speeds[i], speeds[i], false, false, canAccelerate[i], false, true, TransportMode.TRAIN);
			data.rails.add(rail);
			path.add(new PathData(rail, 0, 0, 0, start, end));
		}
		data.sync();
		PathData.writePathCache(path, data, TransportMode.TRAIN);
		return path;
	}
}
