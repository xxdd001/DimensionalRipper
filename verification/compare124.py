"""Alternate the old and new builds to limit host drift. Argument is the 1.1.23 project root."""
import os,sys,subprocess,tempfile
from pathlib import Path
with tempfile.TemporaryDirectory() as tmp:
 runner=Path(__file__).with_name('entity124.py')
 for name,args in [('old',[sys.argv[1]]),('new',[])]:
  subprocess.run([sys.executable,str(runner),*args],check=True,env=dict(os.environ,DR_TEST_CLASSES=tmp+'/'+name))
 for name in ('old','new','new','old','old','new'):
  print(name,flush=True)
  subprocess.run(['java','-ea','-XX:ActiveProcessorCount=4','-cp',tmp+'/'+name,'dev.modzuozhi.core.dimthread.EntityRun124'],check=True,timeout=60)
