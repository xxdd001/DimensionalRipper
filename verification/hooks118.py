"""Signature fixtures only. This cannot exercise the NeoForge transformer."""
from pathlib import Path
import subprocess,tempfile
root=Path(__file__).resolve().parents[1]
base=root/'src/main/java/dev/modzuozhi'
core=base/'core/dimthread'
fixtures={'At': 'package org.spongepowered.asm.mixin.injection; public @interface At {String value(); String target() default "";}', 'ModifyArg': 'package org.spongepowered.asm.mixin.injection; public @interface ModifyArg {String method(); At at(); int index(); int require() default -1;}', 'Mixin': 'package org.spongepowered.asm.mixin; public @interface Mixin {int priority() default 1000; Class<?>[] value() default {}; String[] targets() default {};}', 'Shadow': 'package org.spongepowered.asm.mixin; public @interface Shadow {}', 'Final': 'package org.spongepowered.asm.mixin; public @interface Final {}', 'WrapMethod': 'package com.llamalad7.mixinextras.injector.wrapmethod; public @interface WrapMethod {String method(); int require() default -1;}', 'Unique': 'package org.spongepowered.asm.mixin; public @interface Unique {}', 'Inject': 'package org.spongepowered.asm.mixin.injection; public @interface Inject {String method(); int require() default -1; At at(); boolean cancellable() default false; boolean remap() default true;}', 'CallbackInfo': 'package org.spongepowered.asm.mixin.injection.callback; import dev.modzuozhi.core.dimthread.*; public class CallbackInfo  {  }', 'ClassNode': 'package org.objectweb.asm.tree; import dev.modzuozhi.core.dimthread.*; public class ClassNode  {  }', 'IMixinInfo': 'package org.spongepowered.asm.mixin.extensibility; public interface IMixinInfo{}', 'IMixinConfigPlugin': 'package org.spongepowered.asm.mixin.extensibility; public interface IMixinConfigPlugin {\n          boolean shouldApplyMixin(String t,String m); void onLoad(String pkg); String getRefMapperConfig();\n          void acceptTargets(java.util.Set<String> a,java.util.Set<String> b); java.util.List<String> getMixins();\n          void preApply(String t,org.objectweb.asm.tree.ClassNode n,String m,IMixinInfo i);\n          void postApply(String t,org.objectweb.asm.tree.ClassNode n,String m,IMixinInfo i);\n        }', 'Operation': 'package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<T> {T call(Object... args);}'}
with tempfile.TemporaryDirectory() as tmp:
 w=Path(tmp)
 def stub(pkg, name, text):
  fixtures[name]='package '+pkg+'; '+text
 level='net.minecraft.server.level'
 chunk='net.minecraft.world.level.chunk'
 light='net.minecraft.world.level.lighting'
 corepkg='dev.modzuozhi.core.dimthread'
 stub('dev.modzuozhi','ModZuozhi','public class ModZuozhi {public static boolean isEnabled(){return true;}}')
 stub('net.minecraft.world.level','ChunkPos','public record ChunkPos(long toLong){}')
 stub(chunk,'LevelChunk','public record LevelChunk(net.minecraft.world.level.ChunkPos getPos){}')
 stub(level,'ChunkMap','public class ChunkMap { public Object getDistanceManager(){return null;} public net.minecraft.world.level.chunk.LevelChunk getChunkToSend(long key){return null;} }')
 for n in ['ServerPlayer','ChunkGenerationTask','ThreadedLevelLightEngine']:stub(level,n,'public class '+n+' {}')
 for n in ['IOWorker','ChunkStorage']:stub(chunk+'.storage',n,'public class '+n+' {}')
 stub(chunk+'.status','ChunkStatus','public class ChunkStatus {public static ChunkStatus EMPTY;public int getIndex(){return 0;}public static java.util.List<ChunkStatus> getStatusList(){return java.util.List.of();}}')
 stub(light,'LightEngine','public class LightEngine<A,B> {public boolean hasLightWork(){return true;}public int runLightUpdates(){return 2;}}')
 for n in ['BlockLightEngine','SkyLightEngine']:stub(light,n,'public final class '+n+' extends LightEngine<Object,Object>{}')
 stub(light,'LevelLightEngine','public class LevelLightEngine{}')
 stub('net.minecraft.server.network','PlayerChunkSender','public class PlayerChunkSender{}')
 stub('it.unimi.dsi.fastutil.longs','LongSet','public interface LongSet {boolean isEmpty(); int size(); boolean contains(long k); boolean remove(long k); long[] toLongArray();}')
 stub(corepkg,'ChunkMaintenance','public class ChunkMaintenance {public interface Demand {boolean modzuozhi$maintain(java.util.function.BooleanSupplier b,boolean spare);}}')
 stub(corepkg,'DistanceManagerLock','public class DistanceManagerLock {public static DistanceManagerLock of(Object k){return null;}public boolean tryMaintenance(){return true;}public void unlock(){}}')
 stub('dev.modzuozhi.mixin','ChunkMapUnloadInvoker','public interface ChunkMapUnloadInvoker {void modzuozhi$processUnloads(java.util.function.BooleanSupplier b);}')
 from fixtures119 import extend
 extend(stub,fixtures)
 from fixtures120 import extend as extend120
 extend120(stub,fixtures)
 for n,text in fixtures.items():(w/(n+'.java')).write_text(text)
 (w/'Gate.java').write_text('''import dev.modzuozhi.boot.TerrainPlugin;
 public class Gate {public static void main(String[] args){
  TerrainPlugin p=new TerrainPlugin();
  for (String flag:new String[]{"LayerMachine","LightLayers"}){
    assert !p.shouldApplyMixin("","pkg."+flag+"Mixin");
    System.setProperty("dimensionalripper.experimental"+flag,"true");
    assert p.shouldApplyMixin("","pkg."+flag+"Mixin");
  }
  for (String flag:new String[]{"SendPlan","UnloadBudget","TerrainIO"}){
    assert p.shouldApplyMixin("","pkg."+flag+"Mixin");
    System.setProperty("dimensionalripper.disable"+flag,"true");
    assert !p.shouldApplyMixin("","pkg."+flag+"Mixin");
  }
  assert !p.shouldApplyMixin("","pkg.ChunkStorageIOMixin");
  assert p.shouldApplyMixin("","pkg.ChunkMapTerrainSchedulerMixin");
  System.clearProperty("dimensionalripper.experimentalLayerMachine");
  assert !p.shouldApplyMixin("","pkg.HolderDemandMixin");
  System.setProperty("dimensionalripper.experimentalHolderMachine","true");
  for(String name:new String[]{"HolderDemand","HolderMachine","LayerMachine"}) assert p.shouldApplyMixin("","pkg."+name+"Mixin");
  for(String name:new String[]{"ChunkWire","SectionCount","ChunkPayload"}) assert !p.shouldApplyMixin("","pkg."+name+"Mixin");
  System.setProperty("dimensionalripper.experimentalChunkWire","true");
  for(String name:new String[]{"ChunkWire","SectionCount","ChunkPayload"}) assert p.shouldApplyMixin("","pkg."+name+"Mixin");
  assert p.shouldApplyMixin("","pkg.PlayerRangeMixin");
  System.setProperty("dimensionalripper.disablePlayerRange","true");
  assert !p.shouldApplyMixin("","pkg.PlayerRangeMixin");
  System.clearProperty("dimensionalripper.experimentalHolderMachine");
  System.clearProperty("dimensionalripper.experimentalChunkWire");
  assert !p.shouldApplyMixin("","pkg.HolderStagesMixin");
  assert !p.shouldApplyMixin("","pkg.FullPacketMixin");
  System.setProperty("dimensionalripper.experimentalHolderLife","true");
  System.setProperty("dimensionalripper.experimentalFullPacket","true");
  for(String name:new String[]{"HolderStages","HolderMachine","HolderFence","HolderDemand","LayerMachine","FullPacket","FullPacketSend","SectionCount","ChunkWire","ChunkPayload","BlockTagCopy","HeightCopy"}) assert p.shouldApplyMixin("","pkg."+name+"Mixin");
  System.out.println("PASS 22 hook sources on fixtures, default and opt-in plugin gates");
 }}''')
 src=list(w.glob('*.java'))+[base/'boot/TerrainPlugin.java']
 src.extend(core/(name+'.java') for name in 'LayerMachine LightLayers SendPlan TerrainIO UnloadBudget WireOrder ChunkWire PacketWork MoveGrid HolderMachine TrackingBounds SectionPayload PacketBody BodyCodec HolderLife ViewMemo'.split())
 src.extend(base/'mixin'/(name+'Mixin.java') for name in 'LayerMachine LightLayers SendPlan TerrainIO UnloadBudget ChunkStorageIO PlayerRange HolderDemand HolderMachine MoveGridDirty ChunkWire ChunkPayload SectionCount HolderFence HolderStages FullPacket FullPacketSend HeightCopy BlockTagCopy TrackingViewMemo GenerationChunkHolderScheduler'.split())
 src.append(base/'mixin/HolderStatusAccess.java')
 subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',str(w),*map(str,src)],check=True)
 subprocess.run(['java','-ea','-cp',str(w),'Gate'],check=True)
