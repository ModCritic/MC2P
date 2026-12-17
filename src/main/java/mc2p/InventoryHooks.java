package mc2p;

/** Public door for mixins into package-private Inventory methods. */
public final class InventoryHooks {
	private InventoryHooks() {}

	public static void onTake(int itemId, int collectorId) {
		Inventory.onTake(itemId, collectorId);
	}
}
