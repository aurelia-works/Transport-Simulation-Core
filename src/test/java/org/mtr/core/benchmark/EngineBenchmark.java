package org.mtr.core.benchmark;

import it.unimi.dsi.fastutil.ints.IntIntImmutablePair;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.apache.commons.io.FileUtils;
import org.mtr.core.data.*;
import org.mtr.core.simulation.FileLoader;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;

/**
 * Headless engine benchmarks, run with {@code ./gradlew generateJavaSchemaClasses benchmark}.
 * This is not a test: the numbers are only information and nothing passes or fails.
 * Every benchmark goes through the engine's normal entry points, so the numbers stay comparable as the internals change.
 * The table is printed and also written to {@code build/benchmark/results.txt}.
 */
public final class EngineBenchmark {

	private static final Path ROOT = Paths.get("build/benchmark");
	private static final String DIMENSION = "benchmark";
	private static final int RAILS_PER_ROW = 100;
	private static final int RAIL_LENGTH = 20;
	private static final int ROW_SPACING = 10;
	private static final String ROW_FORMAT = "%-32s | %-20s | %-18s | %10s";
	private static final ObjectArrayList<String> ROWS = new ObjectArrayList<>();

	public static void main(String[] args) throws IOException {
		ROWS.add(String.format(Locale.ROOT, "Java %s (%s), %d processors, max heap %d MB, %s", System.getProperty("java.version"), System.getProperty("java.vendor"), Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() / 1024 / 1024, System.getProperty("os.name")));
		ROWS.add(String.format(Locale.ROOT, ROW_FORMAT, "benchmark", "size", "stat", "ms"));

		worldLoad(10000, 5);
		worldLoad(50000, 3);
		autosave();
		railTickWithClients();
		pathFinding();
		addRow("servlet response", "-", "not measured yet", "-");

		final String table = String.join(System.lineSeparator(), ROWS) + System.lineSeparator();
		System.out.println();
		System.out.print(table);
		Files.createDirectories(ROOT);
		Files.writeString(ROOT.resolve("results.txt"), table, StandardCharsets.UTF_8);
	}

	/**
	 * Saves a network of straight rails with {@link Simulator#stop()}, then times how long a new {@link Simulator} takes to load it.
	 */
	private static void worldLoad(int railCount, int runs) throws IOException {
		final Path root = ROOT.resolve("load-" + railCount);
		final Simulator writer = newEmptySimulator(root);
		writer.rails.addAll(railGrid(railCount));
		writer.stop();

		// Warm-up load, not timed
		new Simulator(DIMENSION, new String[]{DIMENSION}, root, true);

		final double[] times = new double[runs];
		for (int i = 0; i < runs; i++) {
			System.gc();
			final long start = System.nanoTime();
			new Simulator(DIMENSION, new String[]{DIMENSION}, root, true);
			times[i] = millisSince(start);
		}

		addRow("world load", railCount + " rails", "best of " + runs, min(times));
		addRow("world load", railCount + " rails", "mean of " + runs, mean(times));
	}

	/**
	 * Times the rail file saves on their own, through {@link FileLoader#save(boolean)}, which is what an autosave runs for each kind of data.
	 * Between autosaves 5 rails change and 1 is removed.
	 */
	private static void autosave() throws IOException {
		final Path root = ROOT.resolve("autosave");
		FileUtils.deleteDirectory(root.toFile());
		final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
		final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, "rails", true);
		final ObjectArrayList<Rail> grid = railGrid(10000);
		rails.addAll(grid);
		fileLoader.save(false); // The first save writes every file
		fileLoader.save(true); // Autosaves compare reduced hashes, so settle them once

		final int warmUpSaves = 5;
		final int timedSaves = 20;
		final double[] times = new double[timedSaves];
		boolean unexpectedCounts = false;

		for (int i = 0; i < warmUpSaves + timedSaves; i++) {
			// Change 5 rails (a new speed limit keeps the same id, so the same file is rewritten) and remove 1
			for (int j = 0; j < 5; j++) {
				final int index = i * 5 + j;
				final Rail newRail = gridRail(index, 100 + i);
				rails.remove(grid.get(index));
				rails.add(newRail);
				grid.set(index, newRail);
			}
			rails.remove(grid.get(grid.size() - 1 - i));

			final long start = System.nanoTime();
			final IntIntImmutablePair writtenAndDeleted = fileLoader.save(true);
			final double time = millisSince(start);

			unexpectedCounts |= writtenAndDeleted.leftInt() != 5 || writtenAndDeleted.rightInt() != 1;
			if (i >= warmUpSaves) {
				times[i - warmUpSaves] = time;
			}
		}

		final String size = unexpectedCounts ? "10000 rails (CHECK)" : "10000 rails";
		addRow("autosave, 5 changed + 1 removed", size, "mean of " + timedSaves, mean(times));
		addRow("autosave, 5 changed + 1 removed", size, "max of " + timedSaves, max(times));

		fileLoader.save(false);
		final double[] fullTimes = new double[3];
		for (int i = 0; i < fullTimes.length; i++) {
			final long start = System.nanoTime();
			fileLoader.save(false);
			fullTimes[i] = millisSince(start);
		}
		addRow("full save, nothing changed", rails.size() + " rails", "best of 3", min(fullTimes));
	}

	/**
	 * Times {@link Simulator#tick()} on a network of 10,000 rails with 4 clients near different parts of it.
	 * There are no vehicles and no reserved rails, so this is the fixed cost of the rails and clients.
	 */
	private static void railTickWithClients() throws IOException {
		final Simulator simulator = newEmptySimulator(ROOT.resolve("tick"));
		simulator.tick(); // A new simulator first catches up on the last hour, which is quick while it is still empty

		final ObjectArrayList<Rail> grid = railGrid(10000);
		simulator.rails.addAll(grid);
		simulator.sync();

		// The network spans x 0 to 2000 and z 0 to 1000
		final long[][] clientPositions = {{250, 250}, {1750, 250}, {250, 750}, {1750, 750}};
		for (final long[] clientPosition : clientPositions) {
			final Client client = new Client(UUID.randomUUID());
			client.setPositionAndUpdateRadius(new Position(clientPosition[0], 0, clientPosition[1]), 128);
			simulator.clients.add(client);
		}

		final int warmUpTicks = 50;
		final int timedTicks = 200;
		final double[] times = new double[timedTicks];
		for (int i = 0; i < warmUpTicks + timedTicks; i++) {
			final long start = System.nanoTime();
			simulator.tick();
			final double time = millisSince(start);
			simulator.processMessagesS2C(queueObject -> {
			}); // Nothing reads the messages for the clients, so drop them
			if (i >= warmUpTicks) {
				times[i - warmUpTicks] = time;
			}
		}

		addRow("rail tick, 4 clients", "10000 rails", "mean of " + timedTicks, mean(times));
		addRow("rail tick, 4 clients", "10000 rails", "max of " + timedTicks, max(times));
	}

	/**
	 * A depot with many sidings generates its paths ("generate all").
	 * Platform A and platform B are joined by a main line. Each siding is stacked one block above the last
	 * and joins platform A by its own sloping rail. Every siding finds a path to platform A and back from platform B.
	 */
	private static void pathFinding() throws IOException {
		final int sidingCount = 64;
		final int mainLineRails = 100;
		final Simulator simulator = newEmptySimulator(ROOT.resolve("path-finding"));
		simulator.tick(); // Catch up on the last hour while the simulator is still empty

		final long platformBStart = RAIL_LENGTH + (long) mainLineRails * RAIL_LENGTH;
		final Position platformAStart = new Position(0, 0, 0);
		final Position platformAEnd = new Position(RAIL_LENGTH, 0, 0);
		final Position platformBStartPosition = new Position(platformBStart, 0, 0);
		final Position platformBEnd = new Position(platformBStart + RAIL_LENGTH, 0, 0);
		simulator.rails.add(Rail.newPlatformRail(platformAStart, Angle.E, platformAEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		simulator.rails.add(Rail.newPlatformRail(platformBStartPosition, Angle.E, platformBEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		for (int i = 0; i < mainLineRails; i++) {
			final long x = RAIL_LENGTH + (long) i * RAIL_LENGTH;
			simulator.rails.add(straightRail(new Position(x, 0, 0), new Position(x + RAIL_LENGTH, 0, 0), 80));
		}

		final Platform platformA = new Platform(platformAStart, platformAEnd, TransportMode.TRAIN, simulator);
		final Platform platformB = new Platform(platformBStartPosition, platformBEnd, TransportMode.TRAIN, simulator);
		simulator.platforms.add(platformA);
		simulator.platforms.add(platformB);

		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		depot.setCorners(new Position(-250, -1, -5), new Position(-190, sidingCount + 1, 5));
		simulator.depots.add(depot);

		for (int i = 0; i < sidingCount; i++) {
			final Position sidingStart = new Position(-220, i, 0);
			final Position sidingEnd = new Position(-200, i, 0);
			simulator.rails.add(Rail.newSidingRail(sidingStart, Angle.E, sidingEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
			simulator.rails.add(straightRail(sidingEnd, platformAStart, 80));
			simulator.sidings.add(new Siding(sidingStart, sidingEnd, RAIL_LENGTH, TransportMode.TRAIN, simulator));
		}

		final Route route = new Route(TransportMode.TRAIN, simulator);
		route.getRoutePlatforms().add(new RoutePlatformData(platformA.getId()));
		route.getRoutePlatforms().add(new RoutePlatformData(platformB.getId()));
		simulator.routes.add(route);
		depot.getRouteIds().add(route.getId());
		simulator.sync();

		final int sidingsInDepot = depot.savedRails.size();
		Depot.generateDepots(simulator, ObjectArrayList.of(depot));

		final int maxTicks = 10000;
		double worstTick = 0;
		final long start = System.nanoTime();
		int ticks = 0;
		while (depot.getLastGeneratedStatus() == Depot.GeneratedStatus.NONE && ticks < maxTicks) {
			final long tickStart = System.nanoTime();
			simulator.tick();
			worstTick = Math.max(worstTick, millisSince(tickStart));
			simulator.processMessagesS2C(queueObject -> {
			});
			ticks++;
		}
		final double total = millisSince(start);

		final long[] failedSidings = {0};
		depot.getFailedPlatformIds((startId, endId) -> {
		}, count -> failedSidings[0] = count);
		final Depot.GeneratedStatus status = depot.getLastGeneratedStatus();
		final String size = sidingsInDepot + " sidings";
		if (status == Depot.GeneratedStatus.SUCCESSFUL && failedSidings[0] == 0) {
			addRow("path finding, generate all", size, "worst tick", worstTick);
			addRow("path finding, generate all", size, ticks + " ticks total", total);
		} else {
			addRow("path finding, generate all", size, "not measured", status + ", " + failedSidings[0] + " sidings failed");
		}
	}

	/**
	 * Straight rails in rows along the x axis. Each row is one connected line of {@value RAILS_PER_ROW} rails and the rows are {@value ROW_SPACING} blocks apart.
	 */
	private static ObjectArrayList<Rail> railGrid(int railCount) {
		final ObjectArrayList<Rail> rails = new ObjectArrayList<>(railCount);
		for (int i = 0; i < railCount; i++) {
			rails.add(gridRail(i, 80));
		}
		return rails;
	}

	/**
	 * The rail at this index of {@link EngineBenchmark#railGrid(int)}. The same index always gives the same positions, so the same id.
	 */
	private static Rail gridRail(int index, long speedLimit) {
		final long x = (long) (index % RAILS_PER_ROW) * RAIL_LENGTH;
		final long z = (long) (index / RAILS_PER_ROW) * ROW_SPACING;
		return straightRail(new Position(x, 0, z), new Position(x + RAIL_LENGTH, 0, z), speedLimit);
	}

	/**
	 * A plain two-way rail from west to east.
	 */
	private static Rail straightRail(Position west, Position east, long speedLimit) {
		return Rail.newRail(west, Angle.E, east, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), speedLimit, speedLimit, false, false, true, false, true, TransportMode.TRAIN);
	}

	private static Simulator newEmptySimulator(Path root) throws IOException {
		FileUtils.deleteDirectory(root.toFile());
		return new Simulator(DIMENSION, new String[]{DIMENSION}, root, true);
	}

	private static void addRow(String benchmark, String size, String stat, double millis) {
		addRow(benchmark, size, stat, String.format(Locale.ROOT, "%.2f", millis));
	}

	private static void addRow(String benchmark, String size, String stat, String value) {
		final String row = String.format(Locale.ROOT, ROW_FORMAT, benchmark, size, stat, value);
		System.out.println(row);
		ROWS.add(row);
	}

	private static double millisSince(long startNanos) {
		return (System.nanoTime() - startNanos) / 1E6;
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
