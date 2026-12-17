package mc2p.hub;

/**
 * LightmapExtractorMixin: forces the lightmap to be worked out again on the next extract. Here and not inside Sight,
 * since each agent has its own copy of Sight and the game's extractor implements just one interface; not in mc2p.mixin,
 * where Mixin refuses to load anything that isn't a mixin.
 */
public interface LightmapNeedsUpdate {
	void mc2p$needsUpdate();
}
