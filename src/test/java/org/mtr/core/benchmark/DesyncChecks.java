package org.mtr.core.benchmark;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.apache.commons.io.FileUtils;
import org.mtr.core.data.*;
import org.mtr.core.operation.VehicleLiftResponse;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;
import org.mtr.core.tool.Vector;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Headless two-client checks for the multiplayer desync repro list, run with {@code ./gradlew generateJavaSchemaClasses desyncChecks}.
 * These only cover what the engine sends: what each client is told about, and the train positions in it.
 * How a client draws that (limb swing, door animation, smoothing) is not covered and needs two real clients.
 * Nothing passes or fails; the findings are written to {@code build/benchmark/desync-checks.txt}.
 * <p>
 * The network is two loop lines from {@link ScaleSweep} with 10 trains each. Each client keeps the vehicle set it was last sent,
 * as the game client does: a message replaces the set, and no message means nothing changed.
 */
public final class DesyncChecks {

	private static final Path ROOT = Paths.get("build/benchmark/desync");
	private static final String DIMENSION = "benchmark";
	private static final int RADIUS = 128;
	/**
	 * A train counts as one the client must have when its head is this far inside the client's radius, so trains on the edge don't count
	 */
	private static final int MUST_HAVE_MARGIN = 32;
	private static final ObjectArrayList<String> ROWS = new ObjectArrayList<>();

	private static final Object2ObjectOpenHashMap<UUID, LongOpenHashSet> KNOWN = new Object2ObjectOpenHashMap<>();
	private static Field railProgressField;
	private static Field vehiclesField;

	public static void main(String[] args) throws Exception {
		railProgressField = Class.forName("org.mtr.core.generated.data.VehicleSchema").getDeclaredField("railProgress");
		railProgressField.setAccessible(true);
		vehiclesField = Siding.class.getDeclaredField("vehicles");
		vehiclesField.setAccessible(true);

		final Simulator simulator = newNetwork();
		syncAreaCheck(simulator);
		pauseCheck(simulator, 0);
		pauseCheck(simulator, 3000);
		pauseCheck(simulator, 10000);

		final String text = String.join(System.lineSeparator(), ROWS) + System.lineSeparator();
		System.out.println();
		System.out.print(text);
		Files.createDirectories(ROOT);
		Files.writeString(ROOT.getParent().resolve("desync-checks.txt"), text, StandardCharsets.UTF_8);
	}

	/**
	 * P4: does one client leaving, coming back or moving around change what another client is told about?
	 * Client B stays on line 1. Client A starts on line 0, then leaves (as on a dimension change), comes back as a new client,
	 * jumps next to B, and finally jumps between stations every few ticks.
	 */
	private static void syncAreaCheck(Simulator simulator) throws Exception {
		final UUID uuidA = UUID.randomUUID();
		final UUID uuidB = UUID.randomUUID();
		final Position lineZeroStation = stationPosition(0, 2);
		final Position lineOneStation = stationPosition(1, 2);
		final Client clientB = newClient(uuidB, lineOneStation);
		Client clientA = newClient(uuidA, lineZeroStation);
		simulator.clients.clear();
		simulator.clients.add(clientA);
		simulator.clients.add(clientB);
		KNOWN.clear();

		addRow("P4 sync area", "setup", "client A on line 0, client B on line 1, radius " + RADIUS + ", must-have margin " + MUST_HAVE_MARGIN);
		runPhase(simulator, "both present, 100 ticks", 100, clientA, clientB, null);

		simulator.clients.remove(clientA);
		KNOWN.remove(uuidA);
		runPhase(simulator, "A gone, 40 ticks", 40, null, clientB, null);

		clientA = newClient(uuidA, stationPosition(0, 4));
		simulator.clients.add(clientA);
		runPhase(simulator, "A back as a new client, 60 ticks", 60, clientA, clientB, null);

		clientA.setPositionAndUpdateRadius(lineOneStation, RADIUS);
		runPhase(simulator, "A jumps next to B, 60 ticks", 60, clientA, clientB, null);

		final Client movingA = clientA;
		runPhase(simulator, "A jumps every 5 ticks, 200 ticks", 200, clientA, clientB, tick -> {
			if (tick % 5 == 0) {
				movingA.setPositionAndUpdateRadius(stationPosition((tick / 5) % 2, (tick / 10) % ScaleSweep.STATIONS_PER_LINE), RADIUS);
			}
		});
	}

	/**
	 * P3: after the server stops ticking for a while, does any train go backwards, or jump further than it could have travelled?
	 * One client rides along line 0. Every train's rail progress is read just before the pause and just after the catch-up tick.
	 */
	private static void pauseCheck(Simulator simulator, long pauseMillis) throws Exception {
		final Client client = newClient(UUID.randomUUID(), stationPosition(0, 2));
		simulator.clients.clear();
		simulator.clients.add(client);
		KNOWN.clear();
		for (int i = 0; i < 20; i++) {
			tickAndRead(simulator, null);
		}

		final Long2DoubleOpenHashMap before = railProgress(simulator);
		final long pauseStart = System.currentTimeMillis();
		final LongOpenHashSet updatedAfterPause = new LongOpenHashSet();
		if (pauseMillis == 0) {
			// No pause: tick normally for 10 s, to compare the speeds against
			while (System.currentTimeMillis() - pauseStart < 10000) {
				Thread.sleep(ScaleSweep.TICK_MILLIS);
				tickAndRead(simulator, null);
			}
		} else {
			Thread.sleep(pauseMillis);
			tickAndRead(simulator, (uuid, vehicleUpdate) -> updatedAfterPause.add(vehicleUpdate.getVehicle().getId()));
		}
		final double elapsedSeconds = (System.currentTimeMillis() - pauseStart) / 1000D;
		final Long2DoubleOpenHashMap after = railProgress(simulator);

		int backwards = 0;
		int wrapped = 0;
		double worstBackwards = 0;
		double fastest = 0;
		for (final long id : before.keySet()) {
			if (!after.containsKey(id)) {
				continue;
			}
			final double difference = after.get(id) - before.get(id);
			if (difference < -500) {
				wrapped++; // The train finished the loop and its progress started again
			} else if (difference < 0) {
				backwards++;
				worstBackwards = Math.max(worstBackwards, -difference);
			} else {
				fastest = Math.max(fastest, difference / elapsedSeconds);
			}
		}

		final String phase = pauseMillis == 0 ? "no pause, 10 s of normal ticks" : String.format(Locale.ROOT, "pause %.1f s", pauseMillis / 1000D);
		addRow("P3 server pause", phase, String.format(Locale.ROOT, "%d trains compared, %d went backwards (worst %.2f blocks), %d finished a loop", before.size(), backwards, worstBackwards, wrapped));
		addRow("P3 server pause", phase, String.format(Locale.ROOT, "fastest train over the pause %.1f blocks/s, rail limit %.1f blocks/s", fastest, ScaleSweep.SPEED / 3.6));
		addRow("P3 server pause", phase, String.format(Locale.ROOT, "client near line 0 got %d train updates on the catch-up tick, and the missing-train check below", updatedAfterPause.size()));
		runPhase(simulator, phase + ", 40 ticks after", 40, client, null, null);
	}

	/**
	 * Ticks at the server's pace and counts, for each client, the must-have trains it didn't have.
	 */
	private static void runPhase(Simulator simulator, String phase, int ticks, Client clientA, Client clientB, java.util.function.IntConsumer beforeTick) throws Exception {
		final int[] missingA = {0, 0, -1};
		final int[] missingB = {0, 0, -1};
		for (int tick = 0; tick < ticks; tick++) {
			if (beforeTick != null) {
				beforeTick.accept(tick);
			}
			final long start = System.nanoTime();
			tickAndRead(simulator, null);
			count(simulator, clientA, missingA, tick);
			count(simulator, clientB, missingB, tick);
			final long sleep = ScaleSweep.TICK_MILLIS - (long) ScaleSweep.millisSince(start);
			if (sleep > 0) {
				Thread.sleep(sleep);
			}
		}
		if (clientA != null) {
			addRow("P4 sync area", phase, describe("A", missingA));
		}
		if (clientB != null) {
			addRow("P4 sync area", phase, describe("B", missingB));
		}
	}

	/**
	 * @param missing missing train-ticks, ticks with any train missing, and the last tick with a train missing
	 */
	private static void count(Simulator simulator, Client client, int[] missing, int tick) throws ReflectiveOperationException {
		if (client == null) {
			return;
		}
		final LongOpenHashSet known = KNOWN.getOrDefault(client.uuid, new LongOpenHashSet());
		int missingNow = 0;
		for (final Vehicle vehicle : onRouteVehicles(simulator)) {
			final Vector head = vehicle.getHeadPosition();
			final Position position = client.getPosition();
			final double dx = head.x() - position.getX();
			final double dz = head.z() - position.getZ();
			if (Math.sqrt(dx * dx + dz * dz) <= RADIUS - MUST_HAVE_MARGIN && !known.contains(vehicle.getId())) {
				missingNow++;
			}
		}
		missing[0] += missingNow;
		if (missingNow > 0) {
			missing[1]++;
			missing[2] = tick;
		}
	}

	private static String describe(String name, int[] missing) {
		return missing[1] == 0 ? "client " + name + ": never missing a train it should have" : String.format(Locale.ROOT, "client %s: %d missing train-ticks over %d ticks, last on tick %d", name, missing[0], missing[1], missing[2]);
	}

	private static void tickAndRead(Simulator simulator, BiConsumer<UUID, org.mtr.core.operation.VehicleUpdate> onUpdate) {
		simulator.tick();
		simulator.processMessagesS2C(queueObject -> {
			if (queueObject.data instanceof VehicleLiftResponse) {
				final VehicleLiftResponse response = (VehicleLiftResponse) queueObject.data;
				final LongOpenHashSet known = new LongOpenHashSet();
				response.iterateVehiclesToUpdate(vehicleUpdate -> {
					known.add(vehicleUpdate.getVehicle().getId());
					if (onUpdate != null) {
						onUpdate.accept(response.uuid, vehicleUpdate);
					}
				});
				response.iterateVehiclesToKeep(known::add);
				KNOWN.put(response.uuid, known);
			}
		});
	}

	private static Simulator newNetwork() throws Exception {
		FileUtils.deleteDirectory(ROOT.toFile());
		final Simulator simulator = new Simulator(DIMENSION, new String[]{DIMENSION}, ROOT, true);
		simulator.tick();
		final ObjectArrayList<Depot> depots = ObjectArrayList.of(ScaleSweep.addLine(simulator, 0, 10), ScaleSweep.addLine(simulator, 1, 10));
		simulator.sync();
		Depot.generateDepots(simulator, depots);
		int ticks = 0;
		while (depots.stream().anyMatch(depot -> depot.getLastGeneratedStatus() == Depot.GeneratedStatus.NONE) && ticks++ < 10000) {
			simulator.tick();
			simulator.processMessagesS2C(queueObject -> {
			});
		}
		final long warmUpStart = System.currentTimeMillis() - ScaleSweep.WARM_UP_MILLIS;
		for (final Depot depot : depots) {
			depot.setUseRealTime(true);
			depot.setRepeatInfinitely(true);
			depot.getRealTimeDepartures().clear();
			for (int i = 0; i < depot.savedRails.size(); i++) {
				depot.getRealTimeDepartures().add((warmUpStart + 5000 + i * ScaleSweep.DEPARTURE_SPACING) % Utilities.MILLIS_PER_DAY);
			}
			depot.generatePlatformDirectionsAndWriteDeparturesToSidings();
		}
		ScaleSweep.setCurrentMillis(simulator, warmUpStart);
		simulator.tick();
		simulator.processMessagesS2C(queueObject -> {
		});
		addRow("setup", "network", String.format(Locale.ROOT, "2 loop lines, %d trains on route, rail limit %d km/h", onRouteVehicles(simulator).size(), ScaleSweep.SPEED));
		return simulator;
	}

	private static ObjectArrayList<Vehicle> onRouteVehicles(Simulator simulator) throws ReflectiveOperationException {
		final ObjectArrayList<Vehicle> vehicles = new ObjectArrayList<>();
		for (final Siding siding : simulator.sidings) {
			for (final Object object : (Collection<?>) vehiclesField.get(siding)) {
				final Vehicle vehicle = (Vehicle) object;
				if (vehicle.getIsOnRoute()) {
					vehicles.add(vehicle);
				}
			}
		}
		return vehicles;
	}

	private static Long2DoubleOpenHashMap railProgress(Simulator simulator) throws ReflectiveOperationException {
		final Long2DoubleOpenHashMap progress = new Long2DoubleOpenHashMap();
		for (final Vehicle vehicle : onRouteVehicles(simulator)) {
			progress.put(vehicle.getId(), railProgressField.getDouble(vehicle));
		}
		return progress;
	}

	private static Position stationPosition(int line, int station) {
		return new Position((long) station * ScaleSweep.STATION_SPACING + 10, 0, (long) line * ScaleSweep.LINE_SPACING + ScaleSweep.TRACK_SPACING / 2);
	}

	private static Client newClient(UUID uuid, Position position) {
		final Client client = new Client(uuid);
		client.setPositionAndUpdateRadius(position, RADIUS);
		return client;
	}

	private static void addRow(String check, String phase, String finding) {
		final String row = String.format(Locale.ROOT, "%-16s | %-40s | %s", check, phase, finding);
		System.out.println(row);
		ROWS.add(row);
	}
}
