import argparse,os,subprocess,tempfile,zipfile
from pathlib import Path
from xml.etree import ElementTree as ET
def run(*a): subprocess.run(list(map(str,a)),check=True)
def main():
 p=argparse.ArgumentParser();
 for n in ['android-jar','build-tools','jdk','keystore','output']:p.add_argument('--'+n,type=Path,required=True)
 p.add_argument('--alias',default='signinhub');a=p.parse_args(); src=Path(__file__).parent.resolve(); main=src/'app'/'src'/'main'; out=a.output.resolve();out.parent.mkdir(parents=True,exist_ok=True)
 with tempfile.TemporaryDirectory(dir='/data/local/tmp') as td:
  w=Path(td); ET.parse(main/'AndroidManifest.xml').write(w/'AndroidManifest.xml',encoding='utf-8',xml_declaration=True);bt=a.build_tools
  run(bt/'aapt2','compile','--dir',main/'res','-o',w/'res.zip');run(bt/'aapt2','link','-I',a.android_jar,'--manifest',w/'AndroidManifest.xml','--version-code','1','--version-name','1.0','--min-sdk-version','27','--target-sdk-version','35','-o',w/'base.apk',w/'res.zip')
  c=w/'classes';c.mkdir();run(a.jdk/'bin'/'javac','-encoding','UTF-8','-source','8','-target','8','-bootclasspath',a.android_jar,'-d',c,*sorted((main/'java').rglob('*.java')))
  with zipfile.ZipFile(w/'classes.jar','w') as z:
   for f in c.rglob('*.class'):z.write(f,f.relative_to(c).as_posix())
  run(a.jdk/'bin'/'java','-cp',bt/'lib/d8.jar','com.android.tools.r8.D8','--release','--min-api','27','--lib',a.android_jar,'--output',w,w/'classes.jar')
  with zipfile.ZipFile(w/'base.apk','a') as z:z.write(w/'classes.dex','classes.dex')
  run(bt/'zipalign','-f','4',w/'base.apk',w/'aligned.apk');run(a.jdk/'bin'/'java','-jar',bt/'lib/apksigner.jar','sign','--ks',a.keystore,'--ks-key-alias',a.alias,'--ks-pass','env:SIGNHUB_PASS','--out',out,w/'aligned.apk')
if __name__=='__main__':main()
