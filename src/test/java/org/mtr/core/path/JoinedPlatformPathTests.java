package org.mtr.core.path;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.data.*;
import org.mtr.core.tool.Angle;

/** A siding joined straight to a platform, with no track between: the train still finds its way out and back. */
public final class JoinedPlatformPathTests {

	private static final Position FAR = new Position(0, 0, 0);
	private static final Position JOINT = new Position(50, 0, 0);
	private static final Position END = new Position(100, 0, 0);

	@Test
	public void sidingJoinedToPlatform() {
		for (final boolean sidingFromJoint : new boolean[]{false, true}) {
			for (final boolean platformFromJoint : new boolean[]{false, true}) {
				final Data data = new Data() {
				};
				final Siding siding = siding(data, sidingFromJoint);
				final Platform platform = platform(data, platformFromJoint, END, Angle.E);
				data.sync();
				Assertions.assertEquals("0-50 50-100", path(new SidingPathFinder<>(data, siding, platform, -1)));
				Assertions.assertEquals("50-100 0-50", path(new SidingPathFinder<>(data, platform, siding, 0)));
			}
		}
	}

	/** Both leave the joint the same way, so a train would have to turn round where it can't. */
	@Test
	public void sidingAndPlatformLeavingTheSameWay() {
		final Data data = new Data() {
		};
		final Siding siding = siding(data, true);
		final Platform platform = platform(data, true, new Position(0, 0, 10), Angle.W);
		data.sync();
		Assertions.assertNull(path(new SidingPathFinder<>(data, siding, platform, -1)));
	}

	private static Siding siding(Data data, boolean fromJoint) {
		data.rails.add(Rail.newSidingRail(FAR, Angle.E, JOINT, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Siding siding = fromJoint ? new Siding(JOINT, FAR, 50, TransportMode.TRAIN, data) : new Siding(FAR, JOINT, 50, TransportMode.TRAIN, data);
		data.sidings.add(siding);
		return siding;
	}

	private static Platform platform(Data data, boolean fromJoint, Position end, Angle atJoint) {
		data.rails.add(Rail.newPlatformRail(JOINT, atJoint, end, atJoint.getOpposite(), Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Platform platform = fromJoint ? new Platform(JOINT, end, TransportMode.TRAIN, data) : new Platform(end, JOINT, TransportMode.TRAIN, data);
		data.platforms.add(platform);
		return platform;
	}

	/** The rails of the path in the order they are run over, each by the x of its two ends; null if there is no path. */
	private static <T extends AreaBase<T, U>, U extends SavedRailBase<U, T>, V extends AreaBase<V, W>, W extends SavedRailBase<W, V>> String path(SidingPathFinder<T, U, V, W> finder) {
		final ObjectArrayList<PathData> path = new ObjectArrayList<>();
		final ObjectArrayList<SidingPathFinder<T, U, V, W>> finders = ObjectArrayList.of(finder);
		final boolean[] failed = {false};
		for (int i = 0; i < 100 && !finders.isEmpty(); i++) {
			SidingPathFinder.findPathTick(path, finders, 0, () -> {
			}, (start, end) -> failed[0] = true);
		}
		if (failed[0]) {
			return null;
		}
		final StringBuilder result = new StringBuilder();
		path.forEach(pathData -> result.append(result.length() == 0 ? "" : " ").append(pathData.getOrderedPosition1().getX()).append('-').append(pathData.getOrderedPosition2().getX()));
		return result.toString();
	}
}
