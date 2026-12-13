package org.mtr.core.benchmark;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.apache.commons.io.FileUtils;
import org.mtr.core.data.*;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Utilities;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Locale;
import java.util.UUID;

/**
 * Headless engine numbers for whole synthetic networks, run with {@code ./gradlew generateJavaSchemaClasses scaleSweep}.
 * Add {@code -Psweep=big} for the Regional and Stress sizes.
 * Like {@link EngineBenchmark}, nothing passes or fails. The table is written to {@code build/benchmark/scale-sweep.txt}.
 * <p>
 * Each line is a closed loop: an eastbound track with one platform per station, a turn at the east end,
 * a westbound track with a second platform per station, and a turn back at the west end.
 * A depot at the west end holds one siding per train. Every train runs the loop forever (repeat infinitely),
 * so trains never meet head on. Lines are {@value LINE_SPACING} blocks apart and stations {@value STATION_SPACING} blocks apart.
 */
public final class ScaleSweep {

	private static final Path ROOT = Paths.get("build/benchmark/scale-sweep");
	private static final String DIMENSION = "benchmark";
	static final int STATIONS_PER_LINE = 5;
	static final int STATION_SPACING = 400;
	static final int LINE_SPACING = 200;
	static final int TRACK_SPACING = 40;
	private static final int RAIL_LENGTH = 20;
	static final long SPEED = 80;
	private static final long PLATFORM_SPEED = 80;
	static final long DEPARTURE_SPACING = 20000;
	static final long WARM_UP_MILLIS = 10 * 60 * 1000;
	static final int TICK_MILLIS = 50;
	private static final int TIMED_TICKS = 200;
	private static final int CLIENT_RADIUS = 128;
	private static final String ROW_FORMAT = "%-14s | %-26s | %-30s | %12s";
	private static final ObjectArrayList<String> ROWS = new ObjectArrayList<>();

	public static void main(String[] args) throws Exception {
		ROWS.add(String.format(Locale.ROOT, "Java %s (%s), %d processors, max heap %d MB, %s %s", System.getProperty("java.version"), System.getProperty("java.vendor"), Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() / 1024 / 1024, System.getProperty("os.name"), System.getProperty("os.arch")));
		ROWS.add(String.format(Locale.ROOT, ROW_FORMAT, "size", "graph", "stat", "value"));

		if ("big".equals(System.getProperty("sweep"))) {
			// The two biggest sizes from the scan, run on their own because they take longer
			sweep("Regional", 50, 10, true);
			sweep("Stress", 100, 10, true);
		} else {
			// Size sweep: stations and trains grow together, as in the scan's sizes
			sweep("Smoke", 2, 10, true);
			sweep("Metropolitan", 10, 10, true);
			sweep("Large metro", 20, 12.5, true);

			// Train sweep: the Metropolitan graph with fewer trains, so only the train count changes
			sweep("Metro trains", 10, 3, false);
			sweep("Metro trains", 10, 5, false);
		}

		final String table = String.join(System.lineSeparator(), ROWS) + System.lineSeparator();
		System.out.println();
		System.out.print(table);
		Files.createDirectories(ROOT);
		Files.writeString(ROOT.getParent().resolve("scale-sweep.txt"), table, StandardCharsets.UTF_8);
	}

	/**
	 * Builds one network, generates its depots, runs the trains for {@link ScaleSweep#WARM_UP_MILLIS} and then measures it.
	 *
	 * @param trainsPerLine the average number of trains on each line, so 12.5 gives alternating lines 12 and 13 trains
	 * @param full          whether to also measure 4 clients, autosave, load and memory
	 */
	private static void sweep(String name, int lines, double trainsPerLine, boolean full) throws Exception {
		final long usedBefore = usedHeap();
		final Path root = ROOT.resolve(name.replace(' ', '-').toLowerCase(Locale.ROOT) + "-" + lines + "-" + trainsPerLine);
		FileUtils.deleteDirectory(root.toFile());
		Simulator simulator = new Simulator(DIMENSION, new String[]{DIMENSION}, root, true);
		simulator.tick(); // A new simulator first catches up on the last hour, which is quick while it is still empty

		final ObjectArrayList<Depot> depots = new ObjectArrayList<>();
		int trains = 0;
		for (int line = 0; line < lines; line++) {
			final int trainsOnLine = (int) Math.floor(trainsPerLine * (line + 1)) - (int) Math.floor(trainsPerLine * line);
			depots.add(addLine(simulator, line, trainsOnLine));
			trains += trainsOnLine;
		}
		simulator.sync();
		final String graph = String.format(Locale.ROOT, "%d stations, %d trains", lines * STATIONS_PER_LINE, trains);
		addRow(name, graph, "rails / platforms / sidings", simulator.rails.size() + " / " + simulator.platforms.size() + " / " + simulator.sidings.size());

		// Path finding for every depot at once ("generate all")
		Depot.generateDepots(simulator, depots);
		double worstTick = 0;
		int ticks = 0;
		final long pathStart = System.nanoTime();
		while (depots.stream().anyMatch(depot -> depot.getLastGeneratedStatus() == Depot.GeneratedStatus.NONE) && ticks < 100000) {
			final long tickStart = System.nanoTime();
			simulator.tick();
			worstTick = Math.max(worstTick, millisSince(tickStart));
			simulator.processMessagesS2C(queueObject -> {
			});
			ticks++;
		}
		final double pathTotal = millisSince(pathStart);
		final long failedDepots = depots.stream().filter(depot -> depot.getLastGeneratedStatus() != Depot.GeneratedStatus.SUCCESSFUL).count();
		if (failedDepots > 0) {
			addRow(name, graph, "path finding", failedDepots + " depots failed");
			return;
		}
		addRow(name, graph, "path finding worst tick, ms", worstTick);
		addRow(name, graph, "path finding total, ms (" + ticks + " ticks)", pathTotal);

		// Departures in real time, one per siding, so every train starts during the warm-up
		final long warmUpStart = System.currentTimeMillis() - WARM_UP_MILLIS;
		for (final Depot depot : depots) {
			depot.setUseRealTime(true);
			depot.setRepeatInfinitely(true);
			depot.getRealTimeDepartures().clear();
			for (int i = 0; i < depot.savedRails.size(); i++) {
				depot.getRealTimeDepartures().add((warmUpStart + 5000 + i * DEPARTURE_SPACING) % Utilities.MILLIS_PER_DAY);
			}
			depot.generatePlatformDirectionsAndWriteDeparturesToSidings();
		}

		// Warm up: move the clock back, then one tick catches up second by second, as after a pause
		setCurrentMillis(simulator, warmUpStart);
		final long warmUpTimer = System.nanoTime();
		simulator.tick();
		addRow(name, graph, "warm-up catch-up 10 min, ms", millisSince(warmUpTimer));
		addRow(name, graph, "trains on route after warm-up", String.valueOf(runningTrains(simulator)));

		final long[][] clientPositions = new long[4][];
		for (int i = 0; i < clientPositions.length; i++) {
			final int line = (int) ((long) i * lines / clientPositions.length);
			clientPositions[i] = new long[]{(long) (i % STATIONS_PER_LINE) * STATION_SPACING + STATION_SPACING / 2, (long) line * LINE_SPACING + TRACK_SPACING / 2};
		}

		addClients(simulator, clientPositions, 1);
		timedTicks(simulator, name, graph, "1 client");
		if (full) {
			addClients(simulator, clientPositions, 4);
			timedTicks(simulator, name, graph, "4 clients");

			// The first save of a new world writes every file, so time it on its own
			Thread.sleep(TICK_MILLIS * 4);
			simulator.save();
			final long firstSave = System.nanoTime();
			simulator.tick();
			addRow(name, graph, "tick with first save (all files), ms", millisSince(firstSave));
			simulator.processMessagesS2C(queueObject -> {
			});

			// Autosave while trains run: the tick that writes the changed files
			final double[] saveTicks = new double[5];
			for (int i = 0; i < saveTicks.length; i++) {
				Thread.sleep(TICK_MILLIS * 4);
				simulator.save();
				final long start = System.nanoTime();
				simulator.tick();
				saveTicks[i] = millisSince(start);
				simulator.processMessagesS2C(queueObject -> {
				});
			}
			addRow(name, graph, "tick with autosave, mean of 5, ms", mean(saveTicks));
			addRow(name, graph, "tick with autosave, max of 5, ms", max(saveTicks));

			addRow(name, graph, "memory retained, MB", (usedHeap() - usedBefore) / 1024D / 1024);

			// Load: a full save, then a new simulator reads the files
			simulator.stop();
			simulator = null;
			final double[] loads = new double[3];
			for (int i = 0; i < loads.length; i++) {
				final long start = System.nanoTime();
				final Simulator loaded = new Simulator(DIMENSION, new String[]{DIMENSION}, root, true);
				loads[i] = millisSince(start);
				if (i == loads.length - 1) {
					addRow(name, graph, "loaded rails / sidings", loaded.rails.size() + " / " + loaded.sidings.size());
				}
			}
			addRow(name, graph, "world load, best of 3, ms", min(loads));
		}
	}

	/**
	 * Adds one loop line with its stations, platforms, depot, sidings and route.
	 */
	static Depot addLine(Simulator simulator, int line, int trains) {
		final long z = (long) line * LINE_SPACING;
		final long zWest = z + TRACK_SPACING;
		final long lastPlatformEnd = (long) (STATIONS_PER_LINE - 1) * STATION_SPACING + RAIL_LENGTH;
		final ObjectArrayList<Platform> eastbound = new ObjectArrayList<>();
		final ObjectArrayList<Platform> westbound = new ObjectArrayList<>();

		for (int i = 0; i < STATIONS_PER_LINE; i++) {
			final long x = (long) i * STATION_SPACING;
			eastbound.add(addPlatform(simulator, x, z, true));
			westbound.add(addPlatform(simulator, x, zWest, false));

			final Station station = new Station(simulator);
			station.setCorners(new Position(x - 10, -2, z - 10), new Position(x + RAIL_LENGTH + 10, 6, zWest + 10));
			simulator.stations.add(station);

			if (i < STATIONS_PER_LINE - 1) {
				for (long railX = x + RAIL_LENGTH; railX < x + STATION_SPACING; railX += RAIL_LENGTH) {
					simulator.rails.add(oneWay(new Position(railX, 0, z), Angle.E, new Position(railX + RAIL_LENGTH, 0, z), Angle.W, SPEED, false));
					simulator.rails.add(oneWay(new Position(railX + RAIL_LENGTH, 0, zWest), Angle.W, new Position(railX, 0, zWest), Angle.E, SPEED, false));
				}
			}
		}

		// The turn at the east end, then the turn at the west end back onto the eastbound track.
		// Every rail on the line is one-way, so the path finder can never send a train the wrong way down a track.
		final long turn = TRACK_SPACING / 2;
		simulator.rails.add(oneWay(new Position(lastPlatformEnd, 0, z), Angle.E, new Position(lastPlatformEnd + turn, 0, z + turn), Angle.N, SPEED, false));
		simulator.rails.add(oneWay(new Position(lastPlatformEnd + turn, 0, z + turn), Angle.S, new Position(lastPlatformEnd, 0, zWest), Angle.E, SPEED, false));
		simulator.rails.add(oneWay(new Position(0, 0, zWest), Angle.W, new Position(-turn, 0, z + turn), Angle.S, SPEED, false));
		simulator.rails.add(oneWay(new Position(-turn, 0, z + turn), Angle.N, new Position(0, 0, z), Angle.W, SPEED, false));

		// The depot: sidings stacked one block apart, each joining the start of the eastbound track
		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		depot.setCorners(new Position(-250, -1, z - 5), new Position(-190, trains + 1, z + 5));
		// Trains loop the line for ever and never come back to the depot, so this has to be set before the paths are generated
		depot.setRepeatInfinitely(true);
		simulator.depots.add(depot);
		final Position lineStart = new Position(0, 0, z);
		for (int i = 0; i < trains; i++) {
			final Position sidingStart = new Position(-220, i, z);
			final Position sidingEnd = new Position(-200, i, z);
			simulator.rails.add(Rail.newSidingRail(sidingStart, Angle.E, sidingEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
			simulator.rails.add(oneWay(sidingEnd, Angle.E, lineStart, Angle.W, SPEED, false));
			final Siding siding = new Siding(sidingStart, sidingEnd, RAIL_LENGTH, TransportMode.TRAIN, simulator);
			siding.setVehicleCars(ObjectArrayList.of(new VehicleCar("sweep_car", RAIL_LENGTH - 1, 2, 2, RAIL_LENGTH - 3, 0, 0)));
			siding.setMaxVehicles(1);
			simulator.sidings.add(siding);
		}

		final Route route = new Route(TransportMode.TRAIN, simulator);
		eastbound.forEach(platform -> route.getRoutePlatforms().add(new RoutePlatformData(platform.getId())));
		for (int i = westbound.size() - 1; i >= 0; i--) {
			route.getRoutePlatforms().add(new RoutePlatformData(westbound.get(i).getId()));
		}
		simulator.routes.add(route);
		depot.getRouteIds().add(route.getId());
		return depot;
	}

	private static Platform addPlatform(Simulator simulator, long x, long z, boolean eastbound) {
		final Position start = new Position(x, 0, z);
		final Position end = new Position(x + RAIL_LENGTH, 0, z);
		simulator.rails.add(eastbound ? oneWay(start, Angle.E, end, Angle.W, PLATFORM_SPEED, true) : oneWay(end, Angle.W, start, Angle.E, PLATFORM_SPEED, true));
		final Platform platform = new Platform(start, end, TransportMode.TRAIN, simulator);
		simulator.platforms.add(platform);
		return platform;
	}

	private static void addClients(Simulator simulator, long[][] positions, int count) {
		simulator.clients.clear();
		for (int i = 0; i < count; i++) {
			final Client client = new Client(UUID.randomUUID());
			client.setPositionAndUpdateRadius(new Position(positions[i][0], 0, positions[i][1]), CLIENT_RADIUS);
			simulator.clients.add(client);
		}
	}

	/**
	 * Ticks at the game's pace of one tick every {@value TICK_MILLIS} ms, so each tick simulates the same time as on a server.
	 */
	private static void timedTicks(Simulator simulator, String name, String graph, String clients) throws Exception {
		final int warmUpTicks = 40;
		final double[] times = new double[TIMED_TICKS];
		Long2DoubleOpenHashMap progressBefore = null;
		for (int i = 0; i < warmUpTicks + TIMED_TICKS; i++) {
			if (i == warmUpTicks) {
				progressBefore = railProgress(simulator);
			}
			final long start = System.nanoTime();
			simulator.tick();
			simulator.processMessagesS2C(queueObject -> {
			}); // Nothing reads the messages for the clients, so drop them
			final double time = millisSince(start);
			if (i >= warmUpTicks) {
				times[i - warmUpTicks] = time;
			}
			final long sleep = TICK_MILLIS - (long) time;
			if (sleep > 0) {
				Thread.sleep(sleep);
			}
		}
		// A jammed network ticks fast because nothing moves, so count the trains that really moved
		final Long2DoubleOpenHashMap progressAfter = railProgress(simulator);
		final Long2DoubleOpenHashMap before = progressBefore;
		final long moved = progressAfter.long2DoubleEntrySet().stream().filter(entry -> before != null && before.containsKey(entry.getLongKey()) && before.get(entry.getLongKey()) != entry.getDoubleValue()).count();
		addRow(name, graph, "trains that moved, " + clients, moved + " / " + progressAfter.size());
		addRow(name, graph, "tick, " + clients + ", mean of " + TIMED_TICKS + ", ms", mean(times));
		addRow(name, graph, "tick, " + clients + ", 99th of " + TIMED_TICKS + ", ms", percentile(times, 0.99));
		addRow(name, graph, "tick, " + clients + ", max of " + TIMED_TICKS + ", ms", max(times));
	}

	private static Long2DoubleOpenHashMap railProgress(Simulator simulator) throws ReflectiveOperationException {
		final Field vehicles = Siding.class.getDeclaredField("vehicles");
		vehicles.setAccessible(true);
		final Field railProgress = Class.forName("org.mtr.core.generated.data.VehicleSchema").getDeclaredField("railProgress");
		railProgress.setAccessible(true);
		final Long2DoubleOpenHashMap progress = new Long2DoubleOpenHashMap();
		for (final Siding siding : simulator.sidings) {
			for (final Object vehicle : (Collection<?>) vehicles.get(siding)) {
				progress.put(((Vehicle) vehicle).getId(), railProgress.getDouble(vehicle));
			}
		}
		return progress;
	}

	private static int runningTrains(Simulator simulator) throws ReflectiveOperationException {
		final Field vehicles = Siding.class.getDeclaredField("vehicles");
		vehicles.setAccessible(true);
		int count = 0;
		for (final Siding siding : simulator.sidings) {
			for (final Object vehicle : (Collection<?>) vehicles.get(siding)) {
				if (((Vehicle) vehicle).getIsOnRoute()) {
					count++;
				}
			}
		}
		return count;
	}

	static void setCurrentMillis(Simulator simulator, long millis) throws ReflectiveOperationException {
		final Method method = Data.class.getDeclaredMethod("setCurrentMillis", long.class);
		method.setAccessible(true);
		method.invoke(simulator, millis);
	}

	/**
	 * A rail that can only be travelled from {@code from} to {@code to}.
	 */
	private static Rail oneWay(Position from, Angle fromAngle, Position to, Angle toAngle, long speed, boolean platform) {
		return Rail.newRail(from, fromAngle, to, toAngle, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), speed, 0, platform, false, !platform, false, true, TransportMode.TRAIN);
	}

	private static long usedHeap() throws InterruptedException {
		for (int i = 0; i < 3; i++) {
			System.gc();
			Thread.sleep(200);
		}
		return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
	}

	private static void addRow(String name, String graph, String stat, double value) {
		addRow(name, graph, stat, String.format(Locale.ROOT, "%.2f", value));
	}

	private static void addRow(String name, String graph, String stat, String value) {
		final String row = String.format(Locale.ROOT, ROW_FORMAT, name, graph, stat, value);
		System.out.println(row);
		ROWS.add(row);
	}

	static double millisSince(long startNanos) {
		return (System.nanoTime() - startNanos) / 1E6;
	}

	private static double percentile(double[] values, double fraction) {
		final double[] sorted = values.clone();
		java.util.Arrays.sort(sorted);
		return sorted[Math.min(sorted.length - 1, (int) Math.ceil(fraction * sorted.length) - 1)];
	}

	private static double min(double[] values) {
		double result = Double.MAX_VALUE;
		for (final double value : values) {
			result = Math.min(result, value);
		}
		return result;
	}

	private static double max(double[] values) {
		double result = 0;
		for (final double value : values) {
			result = Math.max(result, value);
		}
		return result;
	}

	private static double mean(double[] values) {
		double total = 0;
		for (final double value : values) {
			total += value;
		}
		return total / values.length;
	}
}
