package com.ae2cpi.crafting;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** A calculation-local, client-side level for crafting hooks and their temporary map data. */
final class SimulatedCraftingLevel extends Level {
    private final ServerLevel source;
    private final Map<MapId, MapItemSavedData> maps = new Object2ObjectOpenHashMap<>();
    private int nextMapId;
    private final Scoreboard scoreboard = new Scoreboard();
    private final LevelEntityGetter<Entity> entities = new LevelEntityGetterAdapter<>(
        new EntityLookup<>(),
        new EntitySectionStorage<>(Entity.class,
            ignored -> Visibility.HIDDEN));
    private final ChunkSource chunks = new ChunkSource() {
        private final LevelLightEngine light =
            new LevelLightEngine(this, false, false);

        @Override
        public ChunkAccess getChunk(int x, int z,
                                    ChunkStatus status, boolean required) {
            return new EmptyLevelChunk(SimulatedCraftingLevel.this,
                new ChunkPos(x, z), registryAccess()
                .registryOrThrow(Registries.BIOME)
                .getHolderOrThrow(Biomes.PLAINS));
        }

        @Override
        public void tick(BooleanSupplier time, boolean tickChunks) {
        }
        @Override
        public String gatherStats() {
            return "crafting simulation";
        }
        @Override
        public int getLoadedChunksCount() {
            return 0;
        }
        @Override
        public LevelLightEngine getLightEngine() {
            return light;
        }
        @Override
        public BlockGetter getLevel() {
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

    private static WritableLevelData snapshot(LevelData source) {
        return new Snapshot(source.getSpawnPos(), source.getSpawnAngle(), source.getGameTime(), source.getDayTime(),
            source.isThundering(), source.isRaining(), source.isHardcore(), source.getGameRules().copy(),
            source.getDifficulty(), source.isDifficultyLocked());
    }
    @Override public void levelEvent(Player player, int type, BlockPos pos, int data) { }
    @Override
    public long nextSubTickCount() {
        return 0;
    }

    @Override
    public void gameEvent(Holder<GameEvent> event,
                          Vec3 pos,
                          GameEvent.Context context) {
    }

    @Override
    public LevelTickAccess<Block> getBlockTicks() {
        return BlackholeTickAccess.emptyLevelList();
    }

    @Override
    public LevelTickAccess<Fluid> getFluidTicks() {
        return BlackholeTickAccess.emptyLevelList();
    }
    @Override
    public int getSeaLevel() {
        return source.getSeaLevel();
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return source.getUncachedNoiseBiome(x, y, z);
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
    public FeatureFlagSet enabledFeatures() {
        return source.enabledFeatures();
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
    public float getShade(Direction direction, boolean shade) {
        return source.getShade(direction, shade);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return Blocks.AIR.defaultBlockState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    private record Snapshot(BlockPos spawnPos, float spawnAngle, long gameTime, long dayTime,
                            boolean thundering, boolean raining, boolean hardcore,
                            GameRules gameRules, Difficulty difficulty,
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
        public GameRules getGameRules() {
            return gameRules;
        }
        @Override
        public Difficulty getDifficulty() {
            return difficulty;
        }
        @Override
        public boolean isDifficultyLocked() {
            return difficultyLocked;
        }
        @Override public void setSpawn(BlockPos pos, float angle) { }
    }
}
