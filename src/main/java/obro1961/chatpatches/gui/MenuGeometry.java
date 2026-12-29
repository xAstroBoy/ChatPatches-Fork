package obro1961.chatpatches.gui;

/**
 * Pure positioning math for {@link ContextMenu}, free of any Minecraft types
 * so every supported version shares the exact same behavior.
 */
final class MenuGeometry {
	/** How long the cursor may linger over other rows while travelling to the open submenu. */
	static final long TRAVEL_GRACE_MS = 300;

	private MenuGeometry() {}

	/** An axis-aligned area. The right and bottom edges are exclusive, so adjacent buttons never overlap. */
	record Rect(int x, int y, int w, int h) {
		boolean contains(double px, double py) {
			return px >= x && px < x + w && py >= y && py < y + h;
		}
	}

	/** A column never gets more buttons than this, so a long submenu grows sideways instead of into a wall. */
	static final int MAX_ROWS = 12;

	/**
	 * How a submenu's buttons are split into (top-to-bottom filled) columns.
	 *
	 * @param column The column of each button.
	 * @param y The distance of each button from the top of the submenu.
	 * @param gapAbove Whether each button has a section gap right above it.
	 */
	record Columns(int[] column, int[] y, boolean[] gapAbove, int count, int height) {}

	/** Where a submenu goes, and where its buttons are inside it. */
	record Submenu(Rect area, Columns columns, int buttonW) {
		int buttonX(int index) { return area.x() + columns.column()[index] * buttonW; }
		int buttonY(int index) { return area.y() + columns.y()[index]; }
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(value, Math.max(min, max)));
	}

	/**
	 * Splits buttons into columns that fit the screen's height. A section moves to the next
	 * column as a whole if it can, and the columns are evened out so the last one isn't a stub.
	 *
	 * @param sectionStart Whether each button starts a new section, which puts a gap above it.
	 */
	static Columns wrap(boolean[] sectionStart, int buttonH, int gap, int screenH, int padding) {
		int maxH = screenH - 2 * padding;
		Columns packed = pack(sectionStart, MAX_ROWS, buttonH, gap, maxH);
		// the fewest rows that still need no extra column
		for(int rows = (sectionStart.length + Math.max(1, packed.count()) - 1) / Math.max(1, packed.count()); rows < MAX_ROWS; rows++) {
			Columns even = pack(sectionStart, rows, buttonH, gap, maxH);
			if(even.count() == packed.count()) {
				return even;
			}
		}
		return packed;
	}

	private static Columns pack(boolean[] sectionStart, int rows, int buttonH, int gap, int maxH) {
		int n = sectionStart.length;
		int[] column = new int[n], ys = new int[n];
		boolean[] gapAbove = new boolean[n];
		int col = 0, y = 0, inCol = 0, height = 0;

		for(int i = 0; i < n; i++) {
			boolean section = sectionStart[i] && inCol > 0;
			int top = y + (section ? gap : 0);

			boolean full = inCol == rows || (inCol > 0 && top + buttonH > maxH);
			if(section && !full) {
				int length = 1;
				while(i + length < n && !sectionStart[i + length]) {
					length++;
				}
				// keeps a section together, unless it's too long for any column
				full = (inCol + length > rows || top + length * buttonH > maxH) && length <= rows && length * buttonH <= maxH;
			}
			if(full) {
				col++;
				inCol = 0;
				top = 0;
				section = false;
			}

			column[i] = col;
			ys[i] = top;
			gapAbove[i] = section;
			y = top + buttonH;
			inCol++;
			height = Math.max(height, y);
		}
		return new Columns(column, ys, gapAbove, n == 0 ? 0 : col + 1, height);
	}

	/**
	 * @return The main column's x, as close to the click as possible. It's only moved when
	 * the widest submenu wouldn't fit on either side, as covering the main column would put
	 * a submenu button right under the cursor.
	 */
	static int mainX(int clickX, int mainW, int widestSubmenu, int screenW, int padding) {
		int x = clamp(clickX, padding, screenW - mainW - padding);
		boolean fitsRight = x + mainW + widestSubmenu + padding <= screenW;
		boolean fitsLeft = x - widestSubmenu >= padding;

		return (fitsRight || fitsLeft) ? x : clamp(screenW - padding - widestSubmenu - mainW, padding, x);
	}

	static int mainY(int clickY, int mainH, int screenH, int padding) {
		return clamp(clickY, padding, screenH - mainH - padding);
	}

	/** Places a submenu beside its main button, always fully on-screen if it can possibly fit. */
	static Submenu placeSubmenu(Rect main, Columns columns, int buttonW, int screenW, int screenH, int padding) {
		int w = columns.count() * buttonW;
		int h = columns.height();

		int right = main.x() + main.w();
		int left = main.x() - w;
		int x = (right + w + padding <= screenW) ? right
			: (left >= padding) ? left
			: clamp(right, padding, screenW - w - padding);
		int y = clamp(main.y(), padding, screenH - h - padding);

		return new Submenu(new Rect(x, y, w, h), columns, buttonW);
	}

	/**
	 * Submenus can reach far above or below their main button, so the straight path to one
	 * often crosses other main buttons. Without this check the submenu would be swapped
	 * out before the cursor ever got there.
	 *
	 * @param fromX The last position known to be on the way to (or inside) the open submenu.
	 * @return Whether moving from {@code from} to {@code to} is aimed at the submenu.
	 */
	static boolean isHeadingTo(Rect submenu, double fromX, double fromY, double toX, double toY) {
		double edge = (submenu.x() + submenu.w() / 2.0 >= fromX) ? submenu.x() : submenu.x() + submenu.w();
		double span = edge - fromX;
		if(Math.abs(span) < 1) {
			return false;
		}

		double progress = (toX - fromX) / span;
		if(progress <= 0 || progress > 1) {
			return false; // purely vertical movement is just browsing the main column
		}

		double top = fromY + (submenu.y() - fromY) * progress;
		double bottom = fromY + (submenu.y() + submenu.h() - fromY) * progress;
		return toY >= top - 2 && toY <= bottom + 2;
	}
}
