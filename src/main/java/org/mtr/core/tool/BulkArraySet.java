package org.mtr.core.tool;

import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.ObjectSet;

/**
 * An {@link ObjectArraySet} that can take many new items at once.
 * <p>
 * {@link ObjectArraySet#add} compares the new item with every item already in the set, so loading n saved objects one by one takes
 * n² / 2 comparisons: about 17 s for 50,000 rails. Objects read from save files are all new objects, and saved data types compare by
 * identity, so none of them can already be in the set and the comparisons find nothing.
 */
public class BulkArraySet<K> extends ObjectArraySet<K> {

	/**
	 * Adds every item to the set, in order. Each item must be a different object that is not in the set yet, such as objects just read from files.
	 * This is not checked: a repeated item would be stored twice, so only pass objects the caller has just created.
	 * Any other set gets the items through {@link ObjectSet#addAll}, which checks each one.
	 */
	public static <K> void addAllNew(ObjectSet<K> set, ObjectList<K> items) {
		if (set instanceof BulkArraySet) {
			final BulkArraySet<K> bulkArraySet = (BulkArraySet<K>) set;
			if (bulkArraySet.size + items.size() > bulkArraySet.a.length) {
				final Object[] newArray = new Object[bulkArraySet.size + items.size()];
				System.arraycopy(bulkArraySet.a, 0, newArray, 0, bulkArraySet.size);
				bulkArraySet.a = newArray;
			}
			for (final K item : items) {
				bulkArraySet.a[bulkArraySet.size++] = item;
			}
		} else {
			set.addAll(items);
		}
	}
}
