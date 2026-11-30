package org.mtr.core.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectImmutableList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.serializer.SerializedDataBase;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Utilities;

import javax.annotation.ParametersAreNonnullByDefault;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * {@link VehicleExtraData#copy(int)} copies fields by hand. It must give the same result as the serialize-and-parse copy it replaced,
 * so a field added to the schema but not to the copy fails here.
 */
@ParametersAreNonnullByDefault
public class VehicleExtraDataCopyTests {

	@Test
	public void copyMatchesSerializeAndParse() {
		for (int seed = 0; seed < 60; seed++) {
			final Random random = new Random(seed);
			final VehicleExtraData vehicleExtraData = new VehicleExtraData(new JsonReader(randomData(random)));
			final int pathSize = vehicleExtraData.immutablePath.size();
			final JsonObject sourceObject = Utilities.getJsonObjectFromData(vehicleExtraData);

			for (final int pathUpdateIndex : new int[]{0, 1, pathSize / 2, pathSize - 1, pathSize, random.nextInt(pathSize + 1)}) {
				final JsonObject expectedObject = Utilities.getJsonObjectFromData(new VehicleExtraData(new JsonReader(sourceObject)));
				expectedObject.add("path", expectedPath(vehicleExtraData, sourceObject.getAsJsonArray("path"), pathUpdateIndex));
				final VehicleExtraData copy = vehicleExtraData.copy(pathUpdateIndex);
				Assertions.assertEquals(expectedObject, Utilities.getJsonObjectFromData(copy), String.format("seed %s, path update index %s", seed, pathUpdateIndex));
				Assertions.assertEquals(serialize(vehicleExtraData.immutablePath), serialize(copy.immutablePath));
				Assertions.assertEquals(sourceObject.get("vehicleCars"), serialize(copy.immutableVehicleCars));
			}

			// The copy is serialized later on the server thread, so changing the source afterwards must not change it
			final VehicleExtraData copy = vehicleExtraData.copy(0);
			final JsonObject copyObject = Utilities.getJsonObjectFromData(copy);
			vehicleExtraData.iterateInterchanges((stationName, interchangeColorsForStationName) -> interchangeColorsForStationName.addColor(new InterchangeRouteNamesForColor(random.nextLong())));
			Assertions.assertEquals(copyObject, Utilities.getJsonObjectFromData(copy), String.format("seed %s, source changed after copying", seed));
		}
	}

	private static JsonArray serialize(ObjectImmutableList<? extends SerializedDataBase> list) {
		final JsonArray jsonArray = new JsonArray();
		list.forEach(data -> jsonArray.add(Utilities.getJsonObjectFromData(data)));
		return jsonArray;
	}

	/**
	 * The path the old copy kept: the entries from {@code pathUpdateIndex} up to the stopping point, plus the first entry at the front when the end is reached.
	 */
	private static JsonArray expectedPath(VehicleExtraData vehicleExtraData, JsonArray pathArray, int pathUpdateIndex) {
		final ObjectArrayList<JsonElement> path = new ObjectArrayList<>();
		final int pathSize = vehicleExtraData.immutablePath.size();
		for (int i = pathUpdateIndex; i <= pathSize; i++) {
			if (i == pathSize && pathSize > 0) {
				path.add(0, pathArray.get(0));
			} else if (i == pathUpdateIndex || vehicleExtraData.immutablePath.get(i).getStartDistance() <= vehicleExtraData.getStoppingPoint()) {
				path.add(pathArray.get(i));
			} else {
				break;
			}
		}
		final JsonArray jsonArray = new JsonArray();
		path.forEach(jsonArray::add);
		return jsonArray;
	}

	/**
	 * Every key the schema writes gets a random non-default value, so a new scalar field is covered without changing this test.
	 */
	private static JsonObject randomData(Random random) {
		final JsonObject jsonObject = Utilities.getJsonObjectFromData(new VehicleExtraData(new JsonReader(new JsonObject())));
		double endDistance = 0;

		for (final Map.Entry<String, JsonElement> entry : jsonObject.deepCopy().entrySet()) {
			final String key = entry.getKey();
			if (entry.getValue().isJsonArray()) {
				final JsonArray jsonArray = new JsonArray();
				final int count = random.nextInt(key.equals("path") ? 200 : 6) + (key.equals("path") ? 1 : 0);
				for (int i = 0; i < count; i++) {
					switch (key) {
						case "path":
							final double startDistance = endDistance;
							endDistance = random.nextInt(8) == 0 && i == count - 1 ? Double.MAX_VALUE : startDistance + 1 + random.nextDouble() * 50;
							final Position startPosition = new Position(random.nextInt(1000), random.nextInt(100), random.nextInt(1000));
							final Position endPosition = new Position(random.nextInt(1000), random.nextInt(100), random.nextInt(1000));
							jsonArray.add(Utilities.getJsonObjectFromData(new PathData(null, random.nextLong(), random.nextInt(3) * 10000, i / 10, startDistance, endDistance, startPosition, Angle.values()[random.nextInt(Angle.values().length)], endPosition, Angle.values()[random.nextInt(Angle.values().length)])));
							break;
						case "vehicleCars":
							final double bogiePosition = random.nextDouble() * 5;
							jsonArray.add(Utilities.getJsonObjectFromData(new VehicleCar("car_" + random.nextInt(100), 5 + random.nextDouble() * 20, 2 + random.nextDouble(), bogiePosition, random.nextBoolean() ? bogiePosition : -bogiePosition, random.nextDouble(), random.nextDouble())));
							break;
						case "ridingEntities":
							jsonArray.add(Utilities.getJsonObjectFromData(new VehicleRidingEntity(new UUID(random.nextLong(), random.nextLong()), random.nextInt(10) - 1, random.nextDouble(), random.nextDouble(), random.nextDouble(), random.nextBoolean(), random.nextBoolean(), random.nextBoolean(), random.nextBoolean(), random.nextBoolean(), random.nextBoolean(), random.nextBoolean())));
							break;
						case "interchangeColorsForStationNameList":
							final InterchangeColorsForStationName interchangeColorsForStationName = new InterchangeColorsForStationName(randomString(random));
							for (int j = random.nextInt(3); j >= 0; j--) {
								final InterchangeRouteNamesForColor interchangeRouteNamesForColor = new InterchangeRouteNamesForColor(random.nextLong());
								interchangeRouteNamesForColor.addRouteNames(ObjectArrayList.of(randomString(random), "Route " + j));
								interchangeColorsForStationName.addColor(interchangeRouteNamesForColor);
							}
							jsonArray.add(Utilities.getJsonObjectFromData(interchangeColorsForStationName));
							break;
						default:
							Assertions.fail("New list field " + key + ": add it to this test");
					}
				}
				jsonObject.add(key, jsonArray);
			} else {
				final JsonPrimitive jsonPrimitive = entry.getValue().getAsJsonPrimitive();
				if (jsonPrimitive.isBoolean()) {
					jsonObject.addProperty(key, random.nextInt(4) > 0);
				} else if (jsonPrimitive.isString()) {
					jsonObject.addProperty(key, randomString(random));
				} else if (jsonPrimitive.getAsNumber() instanceof Double) {
					jsonObject.addProperty(key, (random.nextDouble() - 0.2) * Math.pow(10, random.nextInt(10)));
				} else {
					jsonObject.addProperty(key, random.nextBoolean() ? random.nextLong() : random.nextInt(1000));
				}
			}
		}

		// A stopping point inside the path, so the copy stops at different entries
		jsonObject.addProperty("stoppingPoint", random.nextDouble() * Math.min(endDistance, 5000));
		return jsonObject;
	}

	private static String randomString(Random random) {
		final String[] strings = {RouteType.values()[random.nextInt(RouteType.values().length)].toString(), Route.CircularState.values()[random.nextInt(Route.CircularState.values().length)].toString(), "Central 中環", "Line \"" + random.nextInt(100) + "\""};
		return strings[random.nextInt(strings.length)];
	}
}
