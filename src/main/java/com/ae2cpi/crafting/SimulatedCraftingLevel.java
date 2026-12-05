package com.ae2cpi.crafting;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.scores.Scoreboard;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A calculation-local, client-side level for crafting hooks and their temporary map data. */
final class SimulatedCraftingLevel extends Level {
    private final ServerLevel source;
    private final Map<MapId, MapItemSavedData> maps = new HashMap<>();
    private int nextMapId;
    private final Scoreboard scoreboard = new Scoreboard();
    private final LevelEntityGetter<Entity> entities = new net.minecraft.world.level.entity.LevelEntityGetterAdapter<>(
        new net.minecraft.world.level.entity.EntityLookup<>(),
        new net.minecraft.world.level.entity.EntitySectionStorage<>(Entity.class,
            ignored -> net.minecraft.world.level.entity.Visibility.HIDDEN));
    private final ChunkSource chunks = new ChunkSource() {
        private final net.minecraft.world.level.lighting.LevelLightEngine light =
            new net.minecraft.world.level.lighting.LevelLightEngine(this, false, false);

        @Override
        public net.minecraft.world.level.chunk.ChunkAccess getChunk(int x, int z,
                net.minecraft.world.level.chunk.status.ChunkStatus status, boolean required) {
            return new net.minecraft.world.level.chunk.EmptyLevelChunk(SimulatedCraftingLevel.this,
                new net.minecraft.world.level.ChunkPos(x, z), registryAccess()
                    .registryOrThrow(net.minecraft.core.registries.Registries.BIOME)
                    .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
        }

        @Override public void tick(java.util.function.BooleanSupplier time, boolean tickChunks) { }
        @Override
        public String gatherStats() {
            return "crafting simulation";
        }
        @Override
        public int getLoadedChunksCount() {
            return 0;
        }
        @Override
        public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
            return light;
        }
        @Override
        public net.minecraft.world.level.BlockGetter getLevel() {
            return SimulatedCraftingLevel.this;
        }
        @Override
        public boolean hasChunk(int x, int z) {
            return false;
        }
    };

    SimulatedCraftingLevel(ServerLevel source) {
        super(snapshot(source.getLevelData()), source.dimension(), source.registryAccess(),
            source.dimensionTypeRegistration(), source::getProfiler, true, false, 0, 0);
        this.source = source;
    }

    @Override public void gameEvent(Holder<net.minecraft.world.level.gameevent.GameEvent> event,
                                    net.minecraft.world.phys.Vec3 pos,
                                    net.minecraft.world.level.gameevent.GameEvent.Context context) { }
    @Override public void levelEvent(Player player, int type, BlockPos pos, int data) { }
    @Override
    public long nextSubTickCount() {
        return 0;
    }
    @Override public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
        return net.minecraft.world.ticks.BlackholeTickAccess.emptyLevelList();
    }
    @Override public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.material.Fluid> getFluidTicks() {
        return net.minecraft.world.ticks.BlackholeTickAccess.emptyLevelList();
    }
    @Override public Holder<net.minecraft.world.level.biome.Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return source.getUncachedNoiseBiome(x, y, z);
    }
    @Override
    public int getSeaLevel() {
        return source.getSeaLevel();
    }
    @Override
    public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
        return source.enabledFeatures();
    }
    @Override
    public MinecraftServer getServer() {
        return source.getServer();
    }
    @Override
    public ChunkSource getChunkSource() {
        return chunks;
    }
    @Override
    public List<? extends Player> players() {
        return List.of();
    }
    @Override
    public float getShade(net.minecraft.core.Direction direction, boolean shade) {
        return source.getShade(direction, shade);
    }
    @Override public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {
    }
    @Override public void playSeededSound(Player player, double x, double y, double z, Holder<SoundEvent> sound,
                                         SoundSource category, float volume, float pitch, long seed) { }
    @Override public void playSeededSound(Player player, Entity entity, Holder<SoundEvent> sound,
                                         SoundSource category, float volume, float pitch, long seed) { }
    @Override
    public String gatherChunkSourceStats() {
        return "crafting simulation";
    }
    @Override
    public Entity getEntity(int id) {
        return null;
    }
    @Override
    public TickRateManager tickRateManager() {
        return source.tickRateManager();
    }
    @Override
    public MapItemSavedData getMapData(MapId id) {
        return maps.get(id);
    }
    @Override
    public void setMapData(MapId id, MapItemSavedData data) {
        maps.put(id, data);
    }
    @Override
    public MapId getFreeMapId() {
        return new MapId(nextMapId++);
    }
    @Override public void destroyBlockProgress(int breaker, BlockPos pos, int progress) { }
    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }
    @Override
    public RecipeManager getRecipeManager() {
        return source.getRecipeManager();
    }
    @Override
    protected LevelEntityGetter<Entity> getEntities() {
        return entities;
    }
    @Override
    public PotionBrewing potionBrewing() {
        return source.potionBrewing();
    }
    @Override
    public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
        return false;
    }
    @Override public void setDayTimeFraction(float value) { }
    @Override
    public float getDayTimeFraction() {
        return source.getDayTimeFraction();
    }
    @Override
    public float getDayTimePerTick() {
        return source.getDayTimePerTick();
    }
    @Override public void setDayTimePerTick(float value) { }
    @Override
    public BlockState getBlockState(BlockPos pos) {
        return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
    }

    @Override
    public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    private static WritableLevelData snapshot(net.minecraft.world.level.storage.LevelData source) {
        return new Snapshot(source.getSpawnPos(), source.getSpawnAngle(), source.getGameTime(), source.getDayTime(),
            source.isThundering(), source.isRaining(), source.isHardcore(), source.getGameRules().copy(),
            source.getDifficulty(), source.isDifficultyLocked());
    }

    private record Snapshot(BlockPos spawnPos, float spawnAngle, long gameTime, long dayTime,
                            boolean thundering, boolean raining, boolean hardcore,
                            net.minecraft.world.level.GameRules gameRules, net.minecraft.world.Difficulty difficulty,
                            boolean difficultyLocked) implements WritableLevelData {
        @Override
        public BlockPos getSpawnPos() {
            return spawnPos;
        }
        @Override
        public float getSpawnAngle() {
            return spawnAngle;
        }
        @Override
        public long getGameTime() {
            return gameTime;
        }
        @Override
        public long getDayTime() {
            return dayTime;
        }
        @Override
        public boolean isThundering() {
            return thundering;
        }
        @Override
        public boolean isRaining() {
            return raining;
        }
        @Override public void setRaining(boolean value) { }
        @Override
        public boolean isHardcore() {
            return hardcore;
        }
        @Override
        public net.minecraft.world.level.GameRules getGameRules() {
            return gameRules;
        }
        @Override
        public net.minecraft.world.Difficulty getDifficulty() {
            return difficulty;
        }
        @Override
        public boolean isDifficultyLocked() {
            return difficultyLocked;
        }
        @Override public void setSpawn(BlockPos pos, float angle) { }
    }
}
