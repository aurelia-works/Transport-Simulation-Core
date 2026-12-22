package org.mtr.core.data;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.*;
import org.mtr.core.Main;
import org.mtr.core.map.UpdateDynmap;
import org.mtr.core.map.UpdateSquaremap;
import org.mtr.core.serializer.SerializedDataBaseWithId;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.BulkArraySet;

import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

public abstract class Data {

	private long currentMillis;
	/**
	 * Counts calls to {@link #sync()}, so code that caches something about the rails can tell when they were edited
	 */
	private long syncCount;

	// BulkArraySet lets a world load add all saved objects at once (see FileLoader)
	public final ObjectArraySet<Station> stations = new BulkArraySet<>();
	public final ObjectArraySet<Platform> platforms = new BulkArraySet<>();
	public final ObjectArraySet<Siding> sidings = new BulkArraySet<>();
	public final ObjectArraySet<Route> routes = new BulkArraySet<>();
	public final ObjectArraySet<Depot> depots = new BulkArraySet<>();
	public final ObjectArraySet<Lift> lifts = new BulkArraySet<>();
	public final ObjectArraySet<Rail> rails = new BulkArraySet<>();

	public final Long2ObjectOpenHashMap<Station> stationIdMap = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectOpenHashMap<Platform> platformIdMap = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectOpenHashMap<Siding> sidingIdMap = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectOpenHashMap<Route> routeIdMap = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectOpenHashMap<Depot> depotIdMap = new Long2ObjectOpenHashMap<>();
	public final Long2ObjectOpenHashMap<Lift> liftIdMap = new Long2ObjectOpenHashMap<>();
	public final Object2ObjectOpenHashMap<String, Rail> railIdMap = new Object2ObjectOpenHashMap<>();

	public final Object2ObjectOpenHashMap<Position, Object2ObjectOpenHashMap<Position, Rail>> positionsToRail = new Object2ObjectOpenHashMap<>();
	public final Object2ObjectOpenHashMap<Position, Rail> runwaysInbound = new Object2ObjectOpenHashMap<>();
	public final ObjectOpenHashSet<Position> runwaysOutbound = new ObjectOpenHashSet<>();
	public final Long2ObjectOpenHashMap<Position> platformIdToPosition = new Long2ObjectOpenHashMap<>();

	long getSyncCount() {
		return syncCount;
	}

	public void sync() {
		syncCount++;
		try {
			// clear rail connections
			// write rail connections
			positionsToRail.clear();
			rails.forEach(rail -> rail.writePositionsToRailCache(positionsToRail));
			rails.forEach(rail -> rail.writeConnectedRailsCacheFromMap(positionsToRail));

			// clear runways
			// write runways
			runwaysInbound.clear();
			runwaysOutbound.clear();
			rails.forEach(rail -> {
				if (rail.canConnectRemotely()) {
					final Position position1 = rail.getPosition1();
					final Position position2 = rail.getPosition2();
					if (rail.speedLimit1MetersPerMillisecond > 0) {
						if (positionsToRail.get(position1).size() == 1) {
							runwaysInbound.put(position1, rail);
						}
						if (positionsToRail.get(position2).size() == 1) {
							runwaysOutbound.add(position2);
						}
					}
					if (rail.speedLimit2MetersPerMillisecond > 0) {
						if (positionsToRail.get(position2).size() == 1) {
							runwaysInbound.put(position2, rail);
						}
						if (positionsToRail.get(position1).size() == 1) {
							runwaysOutbound.add(position1);
						}
					}
				}
			});

			if (this instanceof Simulator) {
				platforms.removeIf(platform -> platform.isInvalidSavedRail(this));
				sidings.removeIf(siding -> siding.isInvalidSavedRail(this));
			}

			mapIds(stationIdMap, stations);
			mapIds(platformIdMap, platforms);
			mapIds(sidingIdMap, sidings);
			mapIds(routeIdMap, routes);
			mapIds(depotIdMap, depots);
			mapIds(liftIdMap, lifts);
			mapIds(railIdMap, rails);

			mapAreasAndSavedRails(platforms, stations);
			mapAreasAndSavedRails(sidings, depots);

			// clear platform routes
			// clear platform route colors
			// clear platform to position
			// write platform to position
			platformIdToPosition.clear();
			platforms.forEach(platform -> {
				platform.routes.clear();
				platform.routeColors.clear();
				platformIdToPosition.put(platform.getId(), platform.getMidPosition());
			});

			// clear route depots
			// write route platforms
			// write route platform routes
			// write route platform colors
			routes.forEach(route -> {
				route.depots.clear();
				route.getRoutePlatforms().forEach(routePlatformData -> routePlatformData.writePlatformCache(route, platformIdMap));
				route.getRoutePlatforms().removeIf(routePlatformData -> routePlatformData.platform == null);
			});

			// clear depot routes
			// write route depots
			// write depot routes
			// clear all platforms in route
			// write all platforms in route
			// write path data cache
			depots.forEach(depot -> {
				depot.writeRouteCache(routeIdMap);
				depot.writePathCache();
			});

			connectStations();

			if (this instanceof Simulator) {
				try {
					UpdateSquaremap.updateSquaremap((Simulator) this);
				} catch (NoClassDefFoundError ignored) {
				} catch (Exception e) {
					Main.LOGGER.error("", e);
				}
				try {
					UpdateDynmap.updateDynmap((Simulator) this);
				} catch (NoClassDefFoundError ignored) {
				} catch (Exception e) {
					Main.LOGGER.error("", e);
				}
			}
		} catch (Exception e) {
			Main.LOGGER.error("", e);
		}
	}

	/**
	 * Scan along the axis with less station width per unit of network span. Once the next station starts beyond this station's far edge,
	 * every station after it is out of reach too. The exact corner test still decides which transfers exist.
	 */
	private void connectStations() {
		final ObjectArrayList<Station> ordered = new ObjectArrayList<>(stations.size());
		long minX = Long.MAX_VALUE, maxX = Long.MIN_VALUE, minZ = Long.MAX_VALUE, maxZ = Long.MIN_VALUE;
		double widthX = 0, widthZ = 0;
		for (final Station station : stations) {
			station.connectedStations.clear();
			if (AreaBase.validCorners(station)) {
				ordered.add(station);
				minX = Math.min(minX, station.getMinX());
				maxX = Math.max(maxX, station.getMaxX());
				minZ = Math.min(minZ, station.getMinZ());
				maxZ = Math.max(maxZ, station.getMaxZ());
				widthX += (double) station.getMaxX() - station.getMinX() + 1;
				widthZ += (double) station.getMaxZ() - station.getMinZ() + 1;
			}
		}

		if (ordered.size() < 2) {
			return;
		}
		// A single wide station can make the longer axis the worst one to scan.
		final boolean alongX = ((double) maxX - minX + 1) / widthX >= ((double) maxZ - minZ + 1) / widthZ;
		ordered.sort(alongX ? Comparator.comparingLong(Station::getMinX) : Comparator.comparingLong(Station::getMinZ));
		for (int i = 0; i < ordered.size(); i++) {
			final Station first = ordered.get(i);
			// Utilities.isBetween compares as doubles, including both boundaries.
			final double end = alongX ? first.getMaxX() : first.getMaxZ();
			for (int j = i + 1; j < ordered.size(); j++) {
				final Station second = ordered.get(j);
				if ((alongX ? second.getMinX() : second.getMinZ()) > end) {
					break;
				}
				if (first.intersecting(second)) {
					addConnection(first, second);
					addConnection(second, first);
				}
			}
		}
	}

	private void addConnection(Station from, Station to) {
		if (!from.connectedStations.add(to)) {
			// NameColorDataBase compares concatenated strings. Distinct IDs can tie, and the original scan
			// kept whichever matching station came first in the saved order.
			final Station retained = from.connectedStations.get(to);
			for (final Station station : stations) {
				if (station == retained) {
					return;
				}
				if (station == to) {
					from.connectedStations.remove(retained);
					from.connectedStations.add(to);
					return;
				}
			}
		}
	}

	public final long getCurrentMillis() {
		return currentMillis;
	}

	protected final void setCurrentMillis(long currentMillis) {
		this.currentMillis = currentMillis;
	}

	public static <T, U, V, W extends Map<T, X>, X extends Map<U, V>> V tryGet(W map, T key1, U key2, V defaultValue) {
		final V result = tryGet(map, key1, key2);
		return result == null ? defaultValue : result;
	}

	public static <T, U, V, W extends Map<T, X>, X extends Map<U, V>> V tryGet(W map, T key1, U key2) {
		final Map<U, V> innerMap = map.get(key1);
		if (innerMap == null) {
			return null;
		} else {
			return innerMap.get(key2);
		}
	}

	public static <T, U, V extends Map<T, W>, W extends Collection<U>> void put(V map, T key, U newValue, Supplier<W> innerSetSupplier) {
		final W innerSet = map.get(key);
		final W newInnerSet;
		if (innerSet == null) {
			newInnerSet = innerSetSupplier.get();
			map.put(key, newInnerSet);
		} else {
			newInnerSet = innerSet;
		}
		newInnerSet.add(newValue);
	}

	public static <T, U, V extends Map<T, W>, W extends Collection<U>, X extends Collection<U>> void put(V map, T key, X newValue, Supplier<W> innerSetSupplier) {
		final W innerSet = map.get(key);
		final W newInnerSet;
		if (innerSet == null) {
			newInnerSet = innerSetSupplier.get();
			map.put(key, newInnerSet);
		} else {
			newInnerSet = innerSet;
		}
		newInnerSet.addAll(newValue);
	}

	public static <T, U, V, W extends Map<T, X>, X extends Map<U, V>> void put(W map, T key1, U key2, Function<V, V> putValue, Supplier<X> innerMapSupplier) {
		final X innerMap = map.get(key1);
		final X newInnerMap;
		if (innerMap == null) {
			newInnerMap = innerMapSupplier.get();
			map.put(key1, newInnerMap);
		} else {
			newInnerMap = innerMap;
		}
		newInnerMap.put(key2, putValue.apply(newInnerMap.get(key2)));
	}

	private static <U extends NameColorDataBase> void mapIds(Long2ObjectMap<U> map, ObjectSet<U> source) {
		map.clear();
		source.forEach(data -> map.put(data.getId(), data));
	}

	private static <U extends SerializedDataBaseWithId> void mapIds(Object2ObjectMap<String, U> map, ObjectSet<U> source) {
		map.clear();
		source.forEach(data -> map.put(data.getHexId(), data));
	}

	private static <U extends SavedRailBase<U, V>, V extends AreaBase<V, U>> void mapAreasAndSavedRails(ObjectArraySet<U> savedRails, ObjectArraySet<V> areas) {
		areas.forEach(area -> area.savedRails.clear());
		savedRails.forEach(savedRail -> {
			savedRail.area = null;
			final Position pos = savedRail.getMidPosition();
			for (final V area : areas) {
				if (area.isTransportMode(savedRail) && area.inArea(pos)) {
					savedRail.area = area;
					area.savedRails.add(savedRail);
					break;
				}
			}
		});
	}
}
