package org.mtr.core.data;

import it.unimi.dsi.fastutil.objects.ObjectObjectImmutablePair;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Vector;

import java.util.Random;

public final class RailMathPropertyTests {

	private static final double END_TOLERANCE = 0.01;
	private static final int RAILS = 20000;
	private static final int SAMPLES = 32;

	/**
	 * Two nodes stacked vertically (same x and z): the rail has length 0 and used to give a NaN height.
	 */
	@Test
	public void verticallyStackedNodes() {
		final Position position1 = new Position(0, 0, 0);
		final Position position2 = new Position(0, 5, 0);
		for (final Rail.Shape shape : Rail.Shape.values()) {
			for (final double verticalRadius : new double[]{0, 1, 1.25, 100}) {
				final RailMath railMath = new RailMath(position1, Angle.E, position2, Angle.W, shape, verticalRadius);
				Assertions.assertEquals(0, railMath.getLength());
				for (final boolean reverse : new boolean[]{false, true}) {
					final Vector position = railMath.getPosition(0, reverse);
					assertFinite(position, shape + " " + verticalRadius);
					// With no length there is only the start, which sits at the start node
					Assertions.assertTrue(distance(position, position1) < END_TOLERANCE, shape + " " + verticalRadius + " " + position);
				}
			}
		}
	}

	/**
	 * A TWO_RADII rail at the maximum vertical radius (larger radii are clamped to it): the two curves meet in the middle and the height used to be NaN at exactly half the length.
	 */
	@Test
	public void twoRadiiAtMaximumVerticalRadius() {
		final Position position1 = new Position(26, 0, -4);
		final Position position2 = new Position(26, -4, 30);
		final ObjectObjectImmutablePair<Angle, Angle> angles = Rail.getAngles(position1, Angle.S.angleDegrees, position2, Angle.N.angleDegrees);
		final RailMath railMath = new RailMath(position1, angles.left(), position2, angles.right(), Rail.Shape.TWO_RADII, 1000);
		final double length = railMath.getLength();
		Assertions.assertEquals(railMath.getMaxVerticalRadius(), railMath.getVerticalRadius());
		for (int i = 0; i <= 1000; i++) {
			assertFinite(railMath.getPosition(length * i / 1000, false), "sample " + i);
		}
		final Vector middle = railMath.getPosition(length / 2, false);
		assertFinite(middle, "middle");
		Assertions.assertEquals(-2, middle.y(), 1E-6);
		Assertions.assertTrue(distance(railMath.getPosition(0, false), position1) < END_TOLERANCE);
		Assertions.assertTrue(distance(railMath.getPosition(length, false), position2) < END_TOLERANCE);
	}

	/**
	 * Straight TWO_RADII rails at the maximum vertical radius. For some lengths and heights, such as 14 long and 25 high, that radius rounds to just
	 * above the exact one and the middle of the rail used to be NaN.
	 */
	@Test
	public void straightTwoRadiiAtMaximumVerticalRadius() {
		for (int height = 1; height <= 48; height++) {
			for (int length = 1; length <= 64; length++) {
				final Position position1 = new Position(0, 0, 0);
				final Position position2 = new Position(length, height, 0);
				final RailMath railMath = new RailMath(position1, Angle.E, position2, Angle.W, Rail.Shape.TWO_RADII, 100000);
				final double railLength = railMath.getLength();
				for (int i = 0; i <= 64; i++) {
					assertFinite(railMath.getPosition(railLength * i / 64, false), length + " long, " + height + " high, sample " + i);
				}
			}
		}
	}

	@Test
	public void randomRails() {
		final Random random = new Random(20261130L);
		final Angle[] angles = Angle.values();
		final Rail.Shape[] shapes = Rail.Shape.values();
		int validRails = 0;

		for (int i = 0; i < RAILS; i++) {
			final int x1 = random.nextInt(129) - 64;
			final int y1 = random.nextInt(33) - 16;
			final int z1 = random.nextInt(129) - 64;
			final boolean stacked = random.nextInt(20) == 0;
			final Position position1 = new Position(x1, y1, z1);
			final Position position2 = new Position(stacked ? x1 : x1 + random.nextInt(129) - 64, y1 + (random.nextInt(4) == 0 ? 0 : random.nextInt(33) - 16), stacked ? z1 : z1 + random.nextInt(129) - 64);
			if (position1.equals(position2)) {
				continue;
			}

			final Angle angle1;
			final Angle angle2;
			if (random.nextBoolean()) {
				// As the game picks them from the facing of the two rail nodes
				final ObjectObjectImmutablePair<Angle, Angle> railAngles = Rail.getAngles(position1, angles[random.nextInt(angles.length)].angleDegrees, position2, angles[random.nextInt(angles.length)].angleDegrees);
				angle1 = railAngles.left();
				angle2 = railAngles.right();
			} else {
				angle1 = angles[random.nextInt(angles.length)];
				angle2 = angles[random.nextInt(angles.length)];
			}

			final Rail.Shape shape = shapes[random.nextInt(shapes.length)];
			final double verticalRadius = switch (random.nextInt(4)) {
				case 0 -> 0;
				case 1 -> random.nextInt(100);
				case 2 -> random.nextDouble() * 100;
				default -> 1E9; // clamped to the maximum vertical radius
			};

			final RailMath railMath = new RailMath(position1, angle1, position2, angle2, shape, verticalRadius);
			final double length = railMath.getLength();
			final String description = position1 + " " + angle1 + " -> " + position2 + " " + angle2 + " " + shape + " " + verticalRadius;
			Assertions.assertTrue(length >= 0, description);

			for (int j = 0; j <= SAMPLES; j++) {
				final double value = j == SAMPLES ? random.nextDouble() * length : length * j / SAMPLES;
				final Vector position = railMath.getPosition(value, false);
				final Vector positionReversed = railMath.getPosition(value, true);
				assertFinite(position, description + " at " + value);
				assertFinite(positionReversed, description + " at " + value + " reversed");
				Assertions.assertEquals(railMath.getPosition(length - value, false), positionReversed, description + " at " + value);
			}
			assertFinite(railMath.getPosition(length / 2, false), description + " at half");

			if (railMath.isValid() && length > 0) {
				validRails++;
				Assertions.assertTrue(distance(railMath.getPosition(0, false), position1) < END_TOLERANCE, description + " start");
				Assertions.assertTrue(distance(railMath.getPosition(length, false), position2) < END_TOLERANCE, description + " end");
			}
		}

		Assertions.assertTrue(validRails > RAILS / 4, "too few valid rails: " + validRails);
	}

	private static void assertFinite(Vector vector, String description) {
		Assertions.assertTrue(Double.isFinite(vector.x()) && Double.isFinite(vector.y()) && Double.isFinite(vector.z()), description + " " + vector);
	}

	private static double distance(Vector vector, Position position) {
		final double dx = vector.x() - position.getX() - 0.5;
		final double dy = vector.y() - position.getY();
		final double dz = vector.z() - position.getZ() - 0.5;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}
}
