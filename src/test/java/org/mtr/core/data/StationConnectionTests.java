package org.mtr.core.data;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class StationConnectionTests {

	@Test
	void syncKeepsTheOldTransferGraphAndStationOrderWhenAStationMoves() {
		final Data data = new Data() {};
		final Station hall = add(data, "Hall", 10, 10, 10, -10, -10, -10);
		final Station touching = add(data, "Touching", 10, 10, 10, 20, 20, 20);
		final Station inside = add(data, "Inside", 2, 2, 2, 3, 3, 3);
		final Station above = add(data, "Above", 0, 11, 0, 5, 14, 5);
		final Station crossing = add(data, "Crossing", -20, -2, -2, 20, 2, 2);
		final Station far = add(data, "Far", -400, 0, 0, -350, 1, 1);
		final Station incomplete = add(data, "Incomplete", 0, 0, 0, 0, 0, 0);
		incomplete.setCorners(null, null);
		final ArrayList<Station> order = new ArrayList<>(data.stations);
		assertGraph(data, order);
		assertTrue(hall.connectedStations.contains(touching));
		assertTrue(hall.connectedStations.contains(inside));
		assertFalse(hall.connectedStations.contains(above));
		assertFalse(hall.connectedStations.contains(crossing), "intersecting requires a corner, not just overlapping bounds");

		// Rebuild along Z, keeping a shared boundary and clearing the old transfer on both ends.
		far.setCorners(new Position(20, 20, 800), new Position(10, 10, 700));
		touching.setCorners(new Position(10, 10, 700), new Position(20, 20, 690));
		inside.setCorners(null, null);
		assertGraph(data, order);
		assertTrue(touching.connectedStations.contains(far));
		assertTrue(inside.connectedStations.isEmpty());
	}

	@Test
	void transfersKeepTheFirstSavedIdWhenStationSortKeysCollide() {
		final Data data = new Data() {};
		final Station hub = add(data, "Hub", -30, -30, -30, 30, 30, 30);
		final Station first = central(data, 1, 11, 10);
		final Station second = central(data, 11, 1, -10);
		assertEquals(0, first.compareTo(second));
		for (int i = 0; i < 2; i++) {
			data.sync();
			assertEquals(1, hub.connectedStations.size());
			assertEquals(1, hub.connectedStations.first().getId());
		}
	}

	private static Station central(Data data, long id, int color, int offset) {
		final JsonObject saved = new JsonObject();
		saved.addProperty("id", id);
		saved.addProperty("color", color);
		saved.addProperty("name", "Central");
		final Station station = new Station(new JsonReader(saved), data);
		station.setCorners(new Position(offset, 0, offset), new Position(offset + 2, 2, offset + 2));
		data.stations.add(station);
		return station;
	}

	private static Station add(Data data, String name, int x1, int y1, int z1, int x2, int y2, int z2) {
		final Station station = new Station(data);
		station.setName(name);
		station.setCorners(new Position(x1, y1, z1), new Position(x2, y2, z2));
		data.stations.add(station);
		return station;
	}

	private static void assertGraph(Data data, ArrayList<Station> order) {
		data.sync();
		assertEquals(order, new ArrayList<>(data.stations));
		for (final Station from : order) {
			for (final Station to : order) {
				assertEquals(from != to && from.intersecting(to), from.connectedStations.contains(to), from.getName() + " to " + to.getName());
			}
		}
	}
}
