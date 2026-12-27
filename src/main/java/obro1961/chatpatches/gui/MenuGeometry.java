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

	/** Where a submenu goes, and how its buttons are split into (top-to-bottom filled) columns. */
	record Submenu(Rect area, int rows) {
		int buttonX(int index, int buttonW) { return area.x() + (index / rows) * buttonW; }
		int buttonY(int index, int buttonH) { return area.y() + (index % rows) * buttonH; }
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(value, Math.max(min, max)));
	}

	/** @return How many buttons fit in one column without leaving the screen. */
	private static int maxRows(int screenH, int buttonH, int padding) {
		return Math.max(1, (screenH - 2 * padding) / buttonH);
	}

	/** @return The full width of a submenu once it has been wrapped to fit the screen's height. */
	static int submenuWidth(int count, int buttonW, int buttonH, int screenH, int padding) {
		int rows = maxRows(screenH, buttonH, padding);
		return ((count + rows - 1) / rows) * buttonW;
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
	static Submenu placeSubmenu(Rect main, int count, int buttonW, int buttonH, int screenW, int screenH, int padding) {
		int cols = submenuWidth(count, buttonW, buttonH, screenH, padding) / buttonW;
		int rows = (count + cols - 1) / cols;
		int w = cols * buttonW;
		int h = rows * buttonH;

		int right = main.x() + main.w();
		int left = main.x() - w;
		int x = (right + w + padding <= screenW) ? right
			: (left >= padding) ? left
			: clamp(right, padding, screenW - w - padding);
		int y = clamp(main.y(), padding, screenH - h - padding);

		return new Submenu(new Rect(x, y, w, h), rows);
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
