package org.mtr.core.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import it.unimi.dsi.fastutil.objects.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.serializer.JsonWriter;
import org.mtr.core.serializer.MessagePackReader;
import org.mtr.core.serializer.SerializedDataBase;
import org.mtr.core.serializer.SerializedDataBaseWithId;
import org.mtr.core.simulation.FileLoader;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;
import org.mtr.libraries.org.msgpack.core.MessagePack;
import org.mtr.libraries.org.msgpack.core.MessageUnpacker;
import org.mtr.libraries.org.msgpack.value.Value;

import javax.annotation.ParametersAreNonnullByDefault;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Saved data must come back exactly as it was saved. A field that a writer drops, or a reader ignores, loses player data on the next restart.
 * <p>
 * Every saved data type is built with a non-default value in every field it writes, saved through the same {@link FileLoader} and {@link Simulator} code the game uses,
 * loaded into a new {@link Simulator}, and saved again. The test fails when:
 * <ul>
 * <li>a field is missing from the saved file or a new field appears (update {@link #KEYS} and the fixture together),</li>
 * <li>the fixture leaves a field at its default value, so a reader that ignored it would go unnoticed,</li>
 * <li>a loaded object differs from the one that was saved, or</li>
 * <li>saving the loaded data again changes any file.</li>
 * </ul>
 */
@ParametersAreNonnullByDefault
public class SaveRoundTripTests {

	private static final String DIMENSION = "world";
	private static final long SIMULATION_MILLIS = 1_700_000_123_456L;
	// Not the first value of each, which is the default
	private static final String MODE = "BOAT";
	private static final long Y = 64;
	private static final long Z = 5;

	/**
	 * Every key each saved type writes (full data: what {@link Simulator#stop()} saves). Nested objects are checked by the key they are stored under.
	 */
	private static final Object2ObjectOpenHashMap<String, ObjectArrayList<String>> KEYS = new Object2ObjectOpenHashMap<>();

	static {
		final String[] nameColor = {"id", "transportMode", "name", "color"};
		final String[] area = {"position1", "position2"};
		keys("stations", nameColor, area, "zone1", "zone2", "zone3", "exits");
		keys("platforms", nameColor, area, "dwellTime");
		keys("sidings", nameColor, area, "railLength", "vehicleCars", "maxVehicles", "delayedVehicleSpeedIncreasePercentage", "delayedVehicleReduceDwellTimePercentage", "earlyVehicleIncreaseDwellTime", "maxManualSpeed", "manualToAutomaticTime", "acceleration", "deceleration", "pathSidingToMainRoute", "pathMainRouteToSiding", "vehicles");
		keys("routes", nameColor, new String[0], "routeType", "routeNumber", "hidden", "circularState", "routePlatformData");
		keys("depots", nameColor, area, "routeIds", "lastGeneratedMillis", "lastGeneratedStatus", "lastGeneratedFailedStartId", "lastGeneratedFailedEndId", "lastGeneratedFailedSidingCount", "useRealTime", "frequencies", "realTimeDepartures", "repeatInfinitely", "cruisingAltitude", "path");
		keys("lifts", nameColor, new String[0], "height", "width", "depth", "offsetX", "offsetY", "offsetZ", "isDoubleSided", "style", "angle", "railProgress", "speed", "stoppingCoolDown", "floors", "instructions", "ridingEntities");
		keys("rails", new String[0], new String[0], "position1", "angle1", "position2", "angle2", "shape", "verticalRadius", "styles", "speedLimit1", "speedLimit2", "isPlatform", "isSiding", "canAccelerate", "canTurnBack", "canConnectRemotely", "canHaveSignal", "signalColors", "transportMode", "stylesMigratedLegacy");
		keys("settings", new String[0], new String[0], "lastSimulationMillis");
		// Nested
		keys("vehicles", nameColor, new String[0], "speed", "railProgress", "elapsedDwellTime", "nextStoppingIndexAto", "nextStoppingIndexManual", "reversed", "departureIndex", "sidingDepartureTime");
		keys("vehicleCars", new String[0], new String[0], "vehicleId", "length", "width", "bogie1Position", "bogie2Position", "couplingPadding1", "couplingPadding2");
		keys("path", new String[0], new String[0], "savedRailBaseId", "dwellTime", "stopIndex", "startDistance", "endDistance", "startPosition", "startAngle", "endPosition", "endAngle", "shape", "verticalRadius", "speedLimit");
		KEYS.put("pathSidingToMainRoute", KEYS.get("path"));
		KEYS.put("pathMainRouteToSiding", KEYS.get("path"));
		keys("exits", new String[0], new String[0], "name", "destinations");
		keys("routePlatformData", new String[0], new String[0], "platformId", "customDestination");
		keys("floors", new String[0], new String[0], "position", "number", "description");
		keys("instructions", new String[0], new String[0], "floor", "direction");
		keys("ridingEntities", new String[0], new String[0], "clientId", "ridingCar", "x", "y", "z", "isOnGangway", "isDriver", "manualAccelerate", "manualBrake", "manualToggleDoors", "manualToggleAto", "doorOverride");
		for (final String key : new String[]{"position", "position1", "position2", "startPosition", "endPosition"}) {
			keys(key, new String[0], new String[0], "x", "y", "z");
		}
	}

	/**
	 * Full save, as on server stop: build, save, load, save again.
	 */
	@Test
	public void fullSaveRoundTrip() throws IOException {
		final Path root = Files.createTempDirectory("tsc-round-trip-full");
		try {
			writeSettings(root);
			final Simulator original = new Simulator(DIMENSION, new String[]{DIMENSION}, root, false);
			addFixture(original);
			final Object2ObjectAVLTreeMap<String, JsonObject> savedObjects = serializeAll(original, true);
			checkFixtureCoverage(savedObjects);
			original.stop();
			final Object2ObjectAVLTreeMap<String, byte[]> savedFiles = readFiles(root);
			Assertions.assertEquals(8, savedFiles.keySet().stream().map(file -> file.split("/")[1]).distinct().count(), "Every data type should have a file: " + savedFiles.keySet());

			// The saved files hold exactly the fields above
			savedFiles.forEach((file, bytes) -> checkKeys(file.split("/")[1], readMessagePack(bytes), file));

			final Simulator loaded = new Simulator(DIMENSION, new String[]{DIMENSION}, root, false);
			assertSameObjects(savedObjects, serializeAll(loaded, true), "full save, after loading");
			loaded.stop();
			assertSameFiles(savedFiles, readFiles(root));
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * Autosave writes the reduced data ({@link SerializedDataBase#serializeData}) through {@link FileLoader#save(boolean)} with {@code true}.
	 * That leaves out siding paths, depot paths and vehicles, which only the full save on stop writes.
	 */
	@Test
	public void autosaveRoundTrip() throws IOException {
		final Path root = Files.createTempDirectory("tsc-round-trip-autosave");
		try {
			writeSettings(root);
			final Simulator original = new Simulator(DIMENSION, new String[]{DIMENSION}, root, false);
			addFixture(original);
			final Object2ObjectAVLTreeMap<String, JsonObject> savedObjects = serializeAll(original, false);
			autosave(original, root);
			final Object2ObjectAVLTreeMap<String, byte[]> savedFiles = readFiles(root);

			final Simulator loaded = new Simulator(DIMENSION, new String[]{DIMENSION}, root, false);
			assertSameObjects(savedObjects, serializeAll(loaded, false), "autosave, after loading");
			Assertions.assertEquals(0, autosave(loaded, root), "An autosave right after loading should find nothing changed");
			assertSameFiles(savedFiles, readFiles(root));

			// An edit to any object must reach the next autosave
			loaded.stations.forEach(station -> station.setZone2(-9));
			loaded.platforms.forEach(platform -> platform.setDwellTime(31000));
			loaded.sidings.forEach(siding -> siding.setMaxManualSpeed(2.5));
			loaded.routes.forEach(route -> route.setRouteNumber("R2"));
			loaded.depots.forEach(depot -> depot.setCruisingAltitude(400));
			loaded.lifts.forEach(lift -> lift.setStyle("steel"));
			final ObjectArrayList<Rail> editedRails = new ObjectArrayList<>();
			loaded.rails.forEach(rail -> editedRails.add(Rail.copy(rail, new ObjectArrayList<>(new String[]{"edited"}))));
			loaded.rails.clear();
			loaded.rails.addAll(editedRails);
			final Object2ObjectAVLTreeMap<String, JsonObject> editedObjects = serializeAll(loaded, false);
			Assertions.assertEquals(savedObjects.size() - 1, autosave(loaded, root), "Every edited object should be written (all but the settings)");
			assertSameObjects(editedObjects, serializeAll(new Simulator(DIMENSION, new String[]{DIMENSION}, root, false), false), "autosave after edits, after loading");
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * The JSON path (packets from the client's edit screens, and the web API) reads and writes the same fields.
	 */
	@Test
	public void jsonRoundTrip() throws IOException {
		final Path root = Files.createTempDirectory("tsc-round-trip-json");
		try {
			writeSettings(root);
			final Simulator simulator = new Simulator(DIMENSION, new String[]{DIMENSION}, root, false);
			addFixture(simulator);
			checkJson(simulator.stations, readerBase -> new Station(readerBase, simulator));
			checkJson(simulator.platforms, readerBase -> new Platform(readerBase, simulator));
			checkJson(simulator.sidings, readerBase -> new Siding(readerBase, simulator));
			checkJson(simulator.routes, readerBase -> new Route(readerBase, simulator));
			checkJson(simulator.depots, readerBase -> new Depot(readerBase, simulator));
			checkJson(simulator.lifts, readerBase -> new Lift(readerBase, simulator));
			checkJson(simulator.rails, Rail::new);
			checkJson(ObjectArrayList.of(new Settings(SIMULATION_MILLIS)), Settings::new);
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * A small network: a siding rail inside a depot with one vehicle, a connecting rail, a platform rail inside a station, a route and a lift.
	 * Every value is valid, so nothing is clamped or recalculated on load, and none is the field's default.
	 */
	private static void addFixture(Simulator simulator) {
		final long stationId = 0x1111;
		final long platformId = 0x2222;
		final long sidingId = 0x3333;
		final long routeId = 0x4444;
		final long depotId = 0x5555;
		final long liftId = 0x6666;

		simulator.rails.add(new Rail(new JsonReader(rail(0, 20, 40, false, true, "QUADRATIC", 0))));
		simulator.rails.add(new Rail(new JsonReader(rail(40, 20, 160, false, false, "TWO_RADII", 12.5))));
		simulator.rails.add(new Rail(new JsonReader(rail(40, 60, 80, true, false, "QUADRATIC", 0))));

		final JsonObject station = nameColor(stationId, MODE, "Central 中環", 0xFF0000);
		station.add("position1", position(30, Y - 5, Z - 10));
		station.add("position2", position(70, Y + 10, Z + 10));
		station.addProperty("zone1", 3);
		station.addProperty("zone2", -2);
		station.addProperty("zone3", 7);
		final JsonObject exit = new JsonObject();
		exit.addProperty("name", "A1");
		exit.add("destinations", array("Exit Street", "\"Quoted\" Mall"));
		station.add("exits", array(exit));
		simulator.stations.add(new Station(new JsonReader(station), simulator));

		final JsonObject platform = nameColor(platformId, MODE, "1A", 0x00FF00);
		platform.add("position1", position(40, Y, Z));
		platform.add("position2", position(60, Y, Z));
		platform.addProperty("dwellTime", 25000);
		simulator.platforms.add(new Platform(new JsonReader(platform), simulator));

		final JsonObject routePlatformData = new JsonObject();
		routePlatformData.addProperty("platformId", platformId);
		routePlatformData.addProperty("customDestination", "Airport");
		final JsonObject route = nameColor(routeId, MODE, "Red Line", 0xAA0000);
		route.addProperty("routeType", "LIGHT_RAIL");
		route.addProperty("routeNumber", "R1");
		route.addProperty("hidden", true);
		route.addProperty("circularState", "CLOCKWISE");
		route.add("routePlatformData", array(routePlatformData));
		simulator.routes.add(new Route(new JsonReader(route), simulator));

		final JsonObject depot = nameColor(depotId, MODE, "North Depot", 0x0000FF);
		depot.add("position1", position(-10, Y - 5, Z - 10));
		depot.add("position2", position(25, Y + 10, Z + 10));
		depot.add("routeIds", array(routeId));
		depot.addProperty("lastGeneratedMillis", 1_600_000_000_000L);
		depot.addProperty("lastGeneratedStatus", "PATH_NOT_FOUND");
		depot.addProperty("lastGeneratedFailedStartId", 11);
		depot.addProperty("lastGeneratedFailedEndId", 12);
		depot.addProperty("lastGeneratedFailedSidingCount", 2);
		depot.addProperty("useRealTime", true);
		final JsonArray frequencies = new JsonArray();
		for (int hour = 0; hour < 24; hour++) {
			frequencies.add(hour % 5);
		}
		depot.add("frequencies", frequencies);
		depot.add("realTimeDepartures", array(3_600_000L, 7_260_000L));
		depot.addProperty("repeatInfinitely", true);
		depot.addProperty("cruisingAltitude", 320);
		depot.add("path", array(pathData(0, 0, 0, 0, 20, 40), pathData(platformId, 25000, 1, 20, 40, 60)));
		simulator.depots.add(new Depot(new JsonReader(depot), simulator));

		final JsonObject vehicleCar = new JsonObject();
		vehicleCar.addProperty("vehicleId", "sp1900");
		vehicleCar.addProperty("length", 12.5);
		vehicleCar.addProperty("width", 2.75);
		vehicleCar.addProperty("bogie1Position", -3.25);
		vehicleCar.addProperty("bogie2Position", 3.25);
		vehicleCar.addProperty("couplingPadding1", 0.125);
		vehicleCar.addProperty("couplingPadding2", 0.375);
		final JsonObject vehicle = nameColor(0x7777, MODE, "Train 1", 0x123456);
		vehicle.addProperty("speed", 0.0125);
		vehicle.addProperty("railProgress", 5.5);
		vehicle.addProperty("elapsedDwellTime", 1234);
		vehicle.addProperty("nextStoppingIndexAto", 1);
		vehicle.addProperty("nextStoppingIndexManual", 2);
		vehicle.addProperty("reversed", true);
		vehicle.addProperty("departureIndex", 3);
		vehicle.addProperty("sidingDepartureTime", 4567);
		final JsonObject siding = nameColor(sidingId, MODE, "S1", 0x00FFFF);
		siding.add("position1", position(0, Y, Z));
		siding.add("position2", position(20, Y, Z));
		siding.addProperty("railLength", 20.0);
		siding.add("vehicleCars", array(vehicleCar));
		siding.addProperty("maxVehicles", 3);
		siding.addProperty("delayedVehicleSpeedIncreasePercentage", 40);
		siding.addProperty("delayedVehicleReduceDwellTimePercentage", 60);
		siding.addProperty("earlyVehicleIncreaseDwellTime", false);
		siding.addProperty("maxManualSpeed", 1.5);
		siding.addProperty("manualToAutomaticTime", 20000);
		siding.addProperty("acceleration", 0.00001);
		siding.addProperty("deceleration", 0.000012);
		siding.add("pathSidingToMainRoute", array(pathData(sidingId, 0, 0, 0, 0, 20)));
		siding.add("pathMainRouteToSiding", array(pathData(sidingId, 0, 0, 0, 20, 0)));
		siding.add("vehicles", array(vehicle));
		simulator.sidings.add(new Siding(new JsonReader(siding), simulator));

		final JsonObject lift = nameColor(liftId, MODE, "Lift A", 0x888888);
		lift.addProperty("height", 3.5);
		lift.addProperty("width", 2.5);
		lift.addProperty("depth", 2.25);
		lift.addProperty("offsetX", 0.5);
		lift.addProperty("offsetY", 0.25);
		lift.addProperty("offsetZ", -0.5);
		lift.addProperty("isDoubleSided", true);
		lift.addProperty("style", "glass");
		lift.addProperty("angle", "N");
		lift.addProperty("railProgress", 1.5);
		lift.addProperty("speed", 0.002);
		lift.addProperty("stoppingCoolDown", 500);
		lift.add("floors", array(liftFloor(100, "G", "Lobby"), liftFloor(108, "1", "Concourse")));
		final JsonObject instruction = new JsonObject();
		instruction.addProperty("floor", 1);
		instruction.addProperty("direction", "UP");
		lift.add("instructions", array(instruction));
		final JsonObject ridingEntity = new JsonObject();
		ridingEntity.addProperty("clientId", "c0ffee00-0000-4000-8000-000000000001");
		ridingEntity.addProperty("ridingCar", 1);
		ridingEntity.addProperty("x", 0.5);
		ridingEntity.addProperty("y", 1.25);
		ridingEntity.addProperty("z", -0.75);
		for (final String key : new String[]{"isOnGangway", "isDriver", "manualAccelerate", "manualBrake", "manualToggleDoors", "manualToggleAto", "doorOverride"}) {
			ridingEntity.addProperty(key, true);
		}
		lift.add("ridingEntities", array(ridingEntity));
		simulator.lifts.add(new Lift(new JsonReader(lift), simulator));

		// The same steps the simulator runs after loading
		simulator.sync();
		simulator.depots.forEach(Depot::init);
		simulator.rails.forEach(Rail::checkMigrationStatus);
	}

	/**
	 * The settings file is written by the simulator from its clock, so start from a saved clock that isn't the default.
	 */
	private static void writeSettings(Path root) {
		final ObjectArraySet<Settings> settings = new ObjectArraySet<>();
		new FileLoader<>(settings, Settings::new, root.resolve(DIMENSION), "settings", false);
		settings.add(new Settings(SIMULATION_MILLIS));
		new FileLoader<>(settings, Settings::new, root.resolve(DIMENSION), "settings", false).save(false);
	}

	/**
	 * Saves the way {@link Simulator}'s autosave does: reduced data, skipping files whose hash didn't change. A new {@link FileLoader} has no hashes yet,
	 * so it reads the files first, as the simulator did when it loaded.
	 *
	 * @return the number of files written
	 */
	private static int autosave(Simulator simulator, Path root) {
		final Path path = root.resolve(DIMENSION);
		int written = 0;
		written += autosave(simulator.stations, readerBase -> new Station(readerBase, simulator), path, "stations");
		written += autosave(simulator.platforms, readerBase -> new Platform(readerBase, simulator), path, "platforms");
		written += autosave(simulator.sidings, readerBase -> new Siding(readerBase, simulator), path, "sidings");
		written += autosave(simulator.routes, readerBase -> new Route(readerBase, simulator), path, "routes");
		written += autosave(simulator.depots, readerBase -> new Depot(readerBase, simulator), path, "depots");
		written += autosave(simulator.lifts, readerBase -> new Lift(readerBase, simulator), path, "lifts");
		written += autosave(simulator.rails, Rail::new, path, "rails");
		final ObjectArraySet<Settings> settings = new ObjectArraySet<>();
		written += autosave(settings, Settings::new, path, "settings");
		return written;
	}

	private static <T extends SerializedDataBaseWithId> int autosave(ObjectArraySet<T> dataSet, Function<MessagePackReader, T> getData, Path path, String key) {
		final ObjectArraySet<T> filesRead = new ObjectArraySet<>();
		final ObjectArraySet<T> dataToSave = new ObjectArraySet<>();
		final FileLoader<T> fileLoader = new FileLoader<>(filesRead, getData, path, key, false);
		dataToSave.addAll(key.equals("settings") ? filesRead : dataSet);
		// Swap in the data to save without losing the loader's file hashes
		filesRead.clear();
		filesRead.addAll(dataToSave);
		return fileLoader.save(true).leftInt();
	}

	private static Object2ObjectAVLTreeMap<String, JsonObject> serializeAll(Simulator simulator, boolean fullData) {
		final Object2ObjectAVLTreeMap<String, JsonObject> objects = new Object2ObjectAVLTreeMap<>();
		final BiFunction<String, SerializedDataBaseWithId, JsonObject> serialize = (type, data) -> objects.put(type + "/" + data.getHexId(), serialize(data, fullData));
		simulator.stations.forEach(data -> serialize.apply("stations", data));
		simulator.platforms.forEach(data -> serialize.apply("platforms", data));
		simulator.sidings.forEach(data -> serialize.apply("sidings", data));
		simulator.routes.forEach(data -> serialize.apply("routes", data));
		simulator.depots.forEach(data -> serialize.apply("depots", data));
		simulator.lifts.forEach(data -> serialize.apply("lifts", data));
		simulator.rails.forEach(data -> serialize.apply("rails", data));
		// The simulator saves its clock as the settings
		serialize.apply("settings", new Settings(simulator.getCurrentMillis()));
		return objects;
	}

	private static JsonObject serialize(SerializedDataBaseWithId data, boolean fullData) {
		final JsonObject jsonObject = new JsonObject();
		if (fullData) {
			data.serializeFullData(new JsonWriter(jsonObject));
		} else {
			data.serializeData(new JsonWriter(jsonObject));
		}
		return jsonObject;
	}

	private static <T extends SerializedDataBaseWithId> void checkJson(ObjectCollection<T> dataSet, Function<JsonReader, T> newInstance) {
		Assertions.assertFalse(dataSet.isEmpty());
		dataSet.forEach(data -> {
			final JsonObject jsonObject = Utilities.getJsonObjectFromData(data);
			Assertions.assertEquals(Utilities.prettyPrint(jsonObject), Utilities.prettyPrint(Utilities.getJsonObjectFromData(newInstance.apply(new JsonReader(jsonObject.deepCopy())))), "JSON round trip of " + data.getHexId());
		});
	}

	/**
	 * Each saved field must hold a non-default value in at least one fixture object, or a reader that ignores it would still pass.
	 * The default is what a reader gives for a missing key, which is also what an object built in game starts with.
	 */
	private static void checkFixtureCoverage(Object2ObjectAVLTreeMap<String, JsonObject> savedObjects) {
		final Object2ObjectOpenHashMap<String, JsonElement> defaults = new Object2ObjectOpenHashMap<>();
		final Object2ObjectOpenHashMap<String, ObjectArrayList<JsonElement>> values = new Object2ObjectOpenHashMap<>();
		savedObjects.forEach((file, jsonObject) -> collectValues(file.split("/")[0], jsonObject, values));
		collectDefaults("stations", new Station(empty(), null), defaults);
		collectDefaults("platforms", new Platform(empty(), null), defaults);
		collectDefaults("sidings", new Siding(empty(), null), defaults);
		collectDefaults("routes", new Route(empty(), null), defaults);
		collectDefaults("depots", new Depot(empty(), null), defaults);
		collectDefaults("lifts", new Lift(empty(), null), defaults);
		collectDefaults("rails", new Rail(empty()), defaults);
		collectDefaults("vehicles", new Vehicle(empty()), defaults);
		collectDefaults("vehicleCars", new VehicleCar(empty()), defaults);
		collectDefaults("path", new PathData(empty()), defaults);
		collectDefaults("exits", new StationExit(empty()), defaults);
		collectDefaults("routePlatformData", new RoutePlatformData(empty()), defaults);
		collectDefaults("floors", new LiftFloor(empty()), defaults);
		collectDefaults("instructions", new LiftInstruction(empty()), defaults);
		final JsonObject ridingEntity = new JsonObject();
		ridingEntity.addProperty("clientId", new UUID(0, 0).toString()); // required, so it has no default
		collectDefaults("ridingEntities", new VehicleRidingEntity(new JsonReader(ridingEntity)), defaults);
		collectDefaults("position", new Position(empty()), defaults);

		final ObjectArrayList<String> notCovered = new ObjectArrayList<>();
		KEYS.forEach((type, keys) -> keys.forEach(key -> {
			if (!values.containsKey(normalize(type + "." + key))) {
				notCovered.add(type + "." + key);
			}
		}));
		values.forEach((typeAndKey, valueList) -> {
			final JsonElement defaultValue = defaults.get(typeAndKey);
			if (valueList.stream().allMatch(value -> value.equals(defaultValue) || isEmpty(value))) {
				notCovered.add(typeAndKey);
			}
		});
		notCovered.sort(String::compareTo);
		Assertions.assertTrue(notCovered.isEmpty(), "These saved fields are missing or still at their default value. Either a writer or reader dropped them, or the fixture needs a non-default value for them: " + notCovered);
	}

	private static void collectValues(String type, JsonObject jsonObject, Object2ObjectOpenHashMap<String, ObjectArrayList<JsonElement>> values) {
		jsonObject.entrySet().forEach(entry -> {
			values.computeIfAbsent(normalize(type + "." + entry.getKey()), key -> new ObjectArrayList<>()).add(entry.getValue());
			if (entry.getValue().isJsonObject()) {
				collectValues(entry.getKey(), entry.getValue().getAsJsonObject(), values);
			} else if (entry.getValue().isJsonArray()) {
				entry.getValue().getAsJsonArray().forEach(element -> {
					if (element.isJsonObject()) {
						collectValues(entry.getKey(), element.getAsJsonObject(), values);
					}
				});
			}
		});
	}

	private static void collectDefaults(String type, SerializedDataBaseWithId data, Object2ObjectOpenHashMap<String, JsonElement> defaults) {
		collectDefaults(type, serialize(data, true), defaults);
	}

	private static void collectDefaults(String type, SerializedDataBase data, Object2ObjectOpenHashMap<String, JsonElement> defaults) {
		collectDefaults(type, Utilities.getJsonObjectFromData(data), defaults);
	}

	private static void collectDefaults(String type, JsonObject jsonObject, Object2ObjectOpenHashMap<String, JsonElement> defaults) {
		jsonObject.entrySet().forEach(entry -> defaults.put(type + "." + entry.getKey(), entry.getValue()));
	}

	/**
	 * Nested types are stored under several keys, but have one set of defaults.
	 */
	private static String normalize(String typeAndKey) {
		final String[] split = typeAndKey.split("\\.");
		final String type = switch (split[0]) {
			case "pathSidingToMainRoute", "pathMainRouteToSiding" -> "path";
			case "position1", "position2", "startPosition", "endPosition" -> "position";
			default -> split[0];
		};
		return type + "." + split[1];
	}

	private static boolean isEmpty(JsonElement value) {
		return value.isJsonArray() && value.getAsJsonArray().isEmpty();
	}

	private static void checkKeys(String type, JsonObject jsonObject, String location) {
		final ObjectArrayList<String> expectedKeys = KEYS.get(type);
		Assertions.assertNotNull(expectedKeys, "No expected keys for " + type + " in " + location);
		final ObjectAVLTreeSet<String> missing = new ObjectAVLTreeSet<>(expectedKeys);
		missing.removeAll(jsonObject.keySet());
		final ObjectAVLTreeSet<String> extra = new ObjectAVLTreeSet<>(jsonObject.keySet());
		expectedKeys.forEach(extra::remove);
		Assertions.assertTrue(missing.isEmpty() && extra.isEmpty(), String.format("%s (%s): missing %s, unexpected %s. A new saved field needs a non-default value in the fixture and an entry in KEYS.", location, type, missing, extra));
		jsonObject.entrySet().forEach(entry -> {
			if (entry.getValue().isJsonObject()) {
				checkKeys(entry.getKey(), entry.getValue().getAsJsonObject(), location + "." + entry.getKey());
			} else if (entry.getValue().isJsonArray()) {
				entry.getValue().getAsJsonArray().forEach(element -> {
					if (element.isJsonObject()) {
						checkKeys(entry.getKey(), element.getAsJsonObject(), location + "." + entry.getKey() + "[]");
					}
				});
			}
		});
	}

	private static void assertSameObjects(Object2ObjectAVLTreeMap<String, JsonObject> expected, Object2ObjectAVLTreeMap<String, JsonObject> actual, String message) {
		Assertions.assertEquals(expected.keySet(), actual.keySet(), message + ": objects");
		expected.forEach((file, jsonObject) -> Assertions.assertEquals(Utilities.prettyPrint(jsonObject), Utilities.prettyPrint(actual.get(file)), message + ": " + file));
	}

	private static void assertSameFiles(Object2ObjectAVLTreeMap<String, byte[]> expected, Object2ObjectAVLTreeMap<String, byte[]> actual) {
		Assertions.assertEquals(expected.keySet(), actual.keySet(), "Saving again changed the set of files");
		expected.forEach((file, bytes) -> {
			if (!Arrays.equals(bytes, actual.get(file))) {
				Assertions.assertEquals(Utilities.prettyPrint(readMessagePack(bytes)), Utilities.prettyPrint(readMessagePack(actual.get(file))), "Saving again changed " + file);
				Assertions.fail("Saving again changed the bytes of " + file);
			}
		});
	}

	/**
	 * Reads a saved file as raw keys and values, without any data type's reader, so a missing or renamed key shows up as it is on disk.
	 */
	private static JsonObject readMessagePack(byte[] bytes) {
		try (final MessageUnpacker messageUnpacker = MessagePack.newDefaultUnpacker(bytes)) {
			return toJson(messageUnpacker.unpackValue()).getAsJsonObject();
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	private static JsonElement toJson(Value value) {
		if (value.isMapValue()) {
			final JsonObject jsonObject = new JsonObject();
			for (final Map.Entry<Value, Value> entry : value.asMapValue().entrySet()) {
				jsonObject.add(entry.getKey().asStringValue().asString(), toJson(entry.getValue()));
			}
			return jsonObject;
		} else if (value.isArrayValue()) {
			final JsonArray jsonArray = new JsonArray();
			value.asArrayValue().forEach(element -> jsonArray.add(toJson(element)));
			return jsonArray;
		} else if (value.isBooleanValue()) {
			return new JsonPrimitive(value.asBooleanValue().getBoolean());
		} else if (value.isIntegerValue()) {
			return new JsonPrimitive(value.asIntegerValue().asLong());
		} else if (value.isFloatValue()) {
			return new JsonPrimitive(value.asFloatValue().toDouble());
		} else if (value.isStringValue()) {
			return new JsonPrimitive(value.asStringValue().asString());
		} else {
			return JsonNull.INSTANCE;
		}
	}

	private static Object2ObjectAVLTreeMap<String, byte[]> readFiles(Path root) throws IOException {
		final Object2ObjectAVLTreeMap<String, byte[]> files = new Object2ObjectAVLTreeMap<>();
		try (final Stream<Path> stream = Files.walk(root)) {
			for (final Path path : stream.filter(Files::isRegularFile).toList()) {
				files.put(root.relativize(path).toString().replace('\\', '/'), Files.readAllBytes(path));
			}
		}
		return files;
	}

	private static void deleteDirectory(Path root) throws IOException {
		try (final Stream<Path> stream = Files.walk(root)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		}
	}

	private static void keys(String type, String[] keys1, String[] keys2, String... keys3) {
		final ObjectArrayList<String> keys = new ObjectArrayList<>();
		keys.addAll(ObjectArrayList.of(keys1));
		keys.addAll(ObjectArrayList.of(keys2));
		keys.addAll(ObjectArrayList.of(keys3));
		KEYS.put(type, keys);
	}

	private static JsonReader empty() {
		return new JsonReader(new JsonObject());
	}

	private static JsonObject nameColor(long id, String transportMode, String name, long color) {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("id", id);
		jsonObject.addProperty("transportMode", transportMode);
		jsonObject.addProperty("name", name);
		jsonObject.addProperty("color", color);
		return jsonObject;
	}

	private static JsonObject position(long x, long y, long z) {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("x", x);
		jsonObject.addProperty("y", y);
		jsonObject.addProperty("z", z);
		return jsonObject;
	}

	/**
	 * A straight rail along the x axis, stored from {@code x1} to {@code x2}.
	 */
	private static JsonObject rail(long x1, long x2, long speedLimit, boolean isPlatform, boolean isSiding, String shape, double verticalRadius) {
		final boolean main = !isPlatform && !isSiding;
		final JsonObject jsonObject = new JsonObject();
		final boolean forwards = x2 > x1;
		jsonObject.add("position1", position(x1, Y, Z));
		jsonObject.addProperty("angle1", forwards ? "E" : "W");
		jsonObject.add("position2", position(x2, Y, Z));
		jsonObject.addProperty("angle2", forwards ? "W" : "E");
		jsonObject.addProperty("shape", shape);
		jsonObject.addProperty("verticalRadius", verticalRadius);
		jsonObject.add("styles", main ? array("default", "ballast") : new JsonArray());
		jsonObject.addProperty("speedLimit1", speedLimit);
		jsonObject.addProperty("speedLimit2", speedLimit / 2);
		jsonObject.addProperty("isPlatform", isPlatform);
		jsonObject.addProperty("isSiding", isSiding);
		jsonObject.addProperty("canAccelerate", main);
		jsonObject.addProperty("canTurnBack", main);
		jsonObject.addProperty("canConnectRemotely", main);
		jsonObject.addProperty("canHaveSignal", main);
		jsonObject.add("signalColors", main ? array(3L, 14L) : new JsonArray());
		jsonObject.addProperty("transportMode", MODE);
		jsonObject.addProperty("stylesMigratedLegacy", true);
		return jsonObject;
	}

	private static JsonObject pathData(long savedRailBaseId, long dwellTime, long stopIndex, double startDistance, long x1, long x2) {
		final boolean forwards = x2 > x1;
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("savedRailBaseId", savedRailBaseId);
		jsonObject.addProperty("dwellTime", dwellTime);
		jsonObject.addProperty("stopIndex", stopIndex);
		jsonObject.addProperty("startDistance", startDistance + 0.5);
		jsonObject.addProperty("endDistance", startDistance + 0.5 + Math.abs(x2 - x1));
		jsonObject.add("startPosition", position(x1, Y, Z));
		jsonObject.addProperty("startAngle", forwards ? "E" : "W");
		jsonObject.add("endPosition", position(x2, Y, Z));
		jsonObject.addProperty("endAngle", forwards ? "W" : "E");
		return jsonObject;
	}

	private static JsonObject liftFloor(long y, String number, String description) {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.add("position", position(90, y, Z));
		jsonObject.addProperty("number", number);
		jsonObject.addProperty("description", description);
		return jsonObject;
	}

	private static JsonArray array(Object... values) {
		final JsonArray jsonArray = new JsonArray();
		for (final Object value : values) {
			if (value instanceof JsonElement) {
				jsonArray.add((JsonElement) value);
			} else if (value instanceof Number) {
				jsonArray.add((Number) value);
			} else {
				jsonArray.add(value.toString());
			}
		}
		return jsonArray;
	}
}
