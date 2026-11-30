package org.mtr.core.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

/**
 * Frequencies reach departure generation from packets and saved data without going through {@link Depot#setFrequency(int, int)}.
 * Out-of-range values used to make the departure loop spin forever on the server thread.
 */
public final class DepotFrequencyTests implements Utilities {

	private static final Duration TIMEOUT = Duration.ofSeconds(5);
	/**
	 * The highest frequency any depot screen sets (Aurelia's slider; MTR's own goes to 10).
	 */
	private static final int UI_MAX_FREQUENCY = 20;
	private static final long GAME_MILLIS_PER_DAY = 20 * 60 * MILLIS_PER_SECOND;

	private static Simulator simulator;

	@BeforeAll
	static void createSimulator() {
		simulator = TestUtilities.getDefaultSimulator();
	}

	@Test
	public void outOfRangeFrequenciesFinish() throws InterruptedException {
		final long[][] cases = {
				filled(Long.MAX_VALUE),
				filled(Long.MIN_VALUE),
				filled(Integer.MAX_VALUE),
				filled(Integer.MIN_VALUE),
				filled(14400001),
				filled(241),
				filled(-1),
				alternating(4, -1),
				alternating(4, Integer.MIN_VALUE),
				alternating(20, Long.MAX_VALUE),
		};
		for (final long[] frequencies : cases) {
			for (final boolean timeMoving : new boolean[]{true, false}) {
				final LongArrayList departures = generateWithGuard(frequencies, timeMoving, 0);
				assertSortedWithinOneDay(departures);
				// At most one departure per minute of the day
				Assertions.assertTrue(departures.size() <= MILLIS_PER_DAY / (60 * MILLIS_PER_SECOND), () -> departures.size() + " departures for " + Arrays.toString(frequencies));
			}
		}
	}

	@Test
	public void negativeFrequenciesMeanNoDepartures() throws InterruptedException {
		final long[] frequencies = alternating(4, -1);
		final long[] cleaned = alternating(4, 0);
		Assertions.assertEquals(expected(cleaned, true, 0), generateWithGuard(frequencies, true, 0));
	}

	@Test
	public void validFrequenciesUnchanged() throws InterruptedException {
		final Random random = new Random(20261130);
		for (int i = 0; i < 300; i++) {
			final long[] frequencies = new long[HOURS_PER_DAY];
			final int pattern = random.nextInt(3);
			for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
				// Sparse, dense and uniform timetables
				frequencies[hour] = pattern == 0 ? (random.nextInt(3) == 0 ? random.nextInt(UI_MAX_FREQUENCY + 1) : 0) : random.nextInt(UI_MAX_FREQUENCY + 1);
			}
			if (pattern == 2) {
				Arrays.fill(frequencies, frequencies[0]);
			}
			final boolean timeMoving = random.nextBoolean();
			final long gameMillis = random.nextInt((int) GAME_MILLIS_PER_DAY);
			final LongArrayList departures = generateWithGuard(frequencies, timeMoving, gameMillis);
			assertSortedWithinOneDay(departures);
			Assertions.assertEquals(expected(frequencies, timeMoving, gameMillis), departures, () -> Arrays.toString(frequencies));
		}
	}

	/**
	 * Runs the generation on its own thread so that a regression fails the test instead of hanging the build.
	 * The old endless loop kept adding departures, so it either outlives the timeout or runs its thread out of memory.
	 */
	private static LongArrayList generateWithGuard(long[] frequencies, boolean timeMoving, long gameMillis) throws InterruptedException {
		final LongArrayList[] result = new LongArrayList[1];
		final Throwable[] error = new Throwable[1];
		final Thread thread = new Thread(() -> {
			try {
				result[0] = generate(frequencies, timeMoving, gameMillis);
			} catch (Throwable throwable) {
				error[0] = throwable;
			}
		}, "depot-frequency-test");
		thread.setDaemon(true);
		thread.start();
		thread.join(TIMEOUT.toMillis());
		Assertions.assertFalse(thread.isAlive(), () -> "Departure generation did not finish for " + Arrays.toString(frequencies));
		Assertions.assertNull(error[0], () -> "Departure generation failed for " + Arrays.toString(frequencies) + ": " + error[0]);
		return result[0];
	}

	private static LongArrayList generate(long[] frequencies, boolean timeMoving, long gameMillis) throws ReflectiveOperationException {
		simulator.setGameTime(gameMillis, GAME_MILLIS_PER_DAY, timeMoving);
		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		final JsonObject jsonObject = new JsonObject();
		final JsonArray jsonArray = new JsonArray();
		for (final long frequency : frequencies) {
			jsonArray.add(frequency);
		}
		// The packet and saved-data path, which skips the clamp in setFrequency
		jsonObject.add("frequencies", jsonArray);
		depot.updateData(new JsonReader(jsonObject));
		final Siding siding = new Siding(new Position(0, 0, 0), new Position(1, 0, 1), 10, TransportMode.TRAIN, simulator);
		siding.setUnlimitedVehicles(true);
		depot.savedRails.add(siding);
		depot.generatePlatformDirectionsAndWriteDeparturesToSidings();
		final Field field = Siding.class.getDeclaredField("departures");
		field.setAccessible(true);
		return new LongArrayList((LongArrayList) field.get(siding));
	}

	/**
	 * The generation loop as it was before the fix, valid for frequencies of 0 or more.
	 */
	private static LongArrayList expected(long[] frequencies, boolean timeMoving, long gameMillis) {
		simulator.setGameTime(gameMillis, GAME_MILLIS_PER_DAY, timeMoving);
		final long offsetMillis = simulator.getMillisOfGameMidnight();
		final LongArrayList departures = new LongArrayList();
		long lastDeparture = Long.MIN_VALUE;
		for (int i = 0; i < HOURS_PER_DAY; i++) {
			final long frequency = frequencies[timeMoving ? i : simulator.getHour()];
			if (frequency == 0) {
				continue;
			}
			final long intervalMillis = 14400000 / frequency;
			final long hourMinMillis = (long) MILLIS_PER_HOUR * i;
			final long hourMaxMillis = (long) MILLIS_PER_HOUR * (i + 1);
			while (true) {
				final long newDeparture = Math.max(hourMinMillis, lastDeparture + intervalMillis);
				if (newDeparture < hourMaxMillis) {
					departures.add(offsetMillis + newDeparture * GAME_MILLIS_PER_DAY / MILLIS_PER_DAY);
					lastDeparture = newDeparture;
				} else {
					break;
				}
			}
		}
		Collections.sort(departures);
		return departures;
	}

	private static void assertSortedWithinOneDay(LongArrayList departures) {
		final long offsetMillis = simulator.getMillisOfGameMidnight();
		for (int i = 0; i < departures.size(); i++) {
			final long departure = departures.getLong(i);
			Assertions.assertTrue(departure >= offsetMillis && departure < offsetMillis + GAME_MILLIS_PER_DAY, "Departure outside the day: " + departure);
			if (i > 0) {
				Assertions.assertTrue(departures.getLong(i - 1) <= departure, "Departures out of order");
			}
		}
	}

	private static long[] filled(long frequency) {
		final long[] frequencies = new long[HOURS_PER_DAY];
		Arrays.fill(frequencies, frequency);
		return frequencies;
	}

	private static long[] alternating(long even, long odd) {
		final long[] frequencies = new long[HOURS_PER_DAY];
		for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
			frequencies[hour] = hour % 2 == 0 ? even : odd;
		}
		return frequencies;
	}
}
