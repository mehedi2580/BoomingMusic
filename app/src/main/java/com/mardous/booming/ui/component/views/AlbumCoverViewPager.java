/*
 * Copyright (c) 2024 Christians Martínez Alvarado
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.mardous.booming.ui.component.views;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.ViewPager;

import com.mardous.booming.util.Preferences;

import java.util.Arrays;

/**
 * @author Christians M. A. (mardous)
 */
public class AlbumCoverViewPager extends ViewPager {

	private boolean allowSwiping;

	// Sanitized drawing order cached against the raw order it was built from.
	// Only touched on the UI thread, like every other View method.
	private int[] rawDrawingOrder;
	private int[] cachedRawDrawingOrder;
	private int[] cachedDrawingOrder;

	public AlbumCoverViewPager(@NonNull Context context) {
		this(context, null);
	}

	public AlbumCoverViewPager(@NonNull Context context, AttributeSet attrs) {
		super(context, attrs);
		setAllowSwiping(Preferences.INSTANCE.getSwipeOnCover());
	}

	public void setAllowSwiping(boolean allowSwiping) {
		this.allowSwiping = allowSwiping;
	}

	@Override
	public boolean onTouchEvent(MotionEvent ev) {
		if (allowSwiping) {
			return super.onTouchEvent(ev);
		}
		return true;
	}

	/**
	 * ViewPager keeps an internal {@code mDrawingOrderedChildren} list that is only
	 * rebuilt on layout, while adding/removing pages (e.g. when the queue changes and
	 * the adapter is replaced) updates {@link #getChildCount()} immediately. When that
	 * happens in the middle of a touch or hover event dispatch, the base implementation
	 * either throws {@link IndexOutOfBoundsException} or returns an index that is out of
	 * range, crashing the app.
	 * <p>
	 * Falling back to {@code i} for a single slot is not enough: the remaining slots
	 * can still return valid indices from the stale list, so the fallback can duplicate
	 * one child and omit another. Instead, sanitize the whole order into a permutation
	 * of {@code 0..childCount - 1}: keep every valid, unique index the base
	 * implementation returns, and give the slots it cannot answer for the child indices
	 * nobody else claimed. The result is cached against the raw order, so partial
	 * sequences (touch dispatch stopping early, hover, draw) all read the same mapping,
	 * and any child-count or raw-order change rebuilds it.
	 */
	@Override
	protected int getChildDrawingOrder(int childCount, int i) {
		if (childCount <= 0) {
			// No child exists, so no valid index does either; dispatch never
			// calls this with an empty pager, but stay safe if it ever does.
			return 0;
		}
		final int slot = Math.min(Math.max(i, 0), childCount - 1);
		if (rawDrawingOrder == null || rawDrawingOrder.length != childCount) {
			rawDrawingOrder = new int[childCount];
		}
		for (int j = 0; j < childCount; j++) {
			try {
				rawDrawingOrder[j] = super.getChildDrawingOrder(childCount, j);
			} catch (IndexOutOfBoundsException ignored) {
				rawDrawingOrder[j] = -1;
			}
		}
		if (cachedDrawingOrder != null
				&& cachedDrawingOrder.length == childCount
				&& Arrays.equals(cachedRawDrawingOrder, rawDrawingOrder)) {
			return cachedDrawingOrder[slot];
		}
		final int[] drawingOrder = new int[childCount];
		final boolean[] claimed = new boolean[childCount];
		for (int j = 0; j < childCount; j++) {
			final int result = rawDrawingOrder[j];
			if (result >= 0 && result < childCount && !claimed[result]) {
				drawingOrder[j] = result;
				claimed[result] = true;
			} else {
				drawingOrder[j] = -1;
			}
		}
		int unclaimed = 0;
		for (int j = 0; j < childCount; j++) {
			if (drawingOrder[j] < 0) {
				while (claimed[unclaimed]) {
					unclaimed++;
				}
				drawingOrder[j] = unclaimed;
				claimed[unclaimed] = true;
			}
		}
		cachedRawDrawingOrder = rawDrawingOrder.clone();
		cachedDrawingOrder = drawingOrder;
		return drawingOrder[slot];
	}
}
