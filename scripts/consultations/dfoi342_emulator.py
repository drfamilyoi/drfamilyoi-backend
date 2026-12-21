"""Android-only test input/semantics for the already running emulator.
Uses disposable credentials from ignored target state; no Windows UI automation.
Usage: dump | tap <exact label> | text <literal> | password <fixture index> | email <fixture index> | back
"""
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = r'C:\Users\LEGION\AppData\Local\Android\Sdk\platform-tools\adb.exe'
ROOT = Path(__file__).resolve().parents[2]


def adb(*args):
    return subprocess.run([ADB,'-s','emulator-5554',*args],check=True,capture_output=True).stdout.decode('utf-8')


def nodes():
    raw=adb('exec-out','uiautomator','dump','/dev/tty')
    return list(ET.fromstring(raw[raw.index('<?xml'):raw.index('</hierarchy>')+len('</hierarchy>')]).iter('node'))


def main():
    command=sys.argv[1]
    ns=nodes()
    if command=='dump':
        for n in ns:
            a=n.attrib
            if a.get('content-desc') or a.get('text') or a.get('class')=='android.widget.EditText':
                summary={k:a.get(k) for k in ['class','content-desc','text','hint','clickable','enabled','focused','password','bounds']}
                if a.get('password')=='true': summary['text']='[redacted]'
                print(json.dumps(summary,ensure_ascii=False))
    elif command=='tap':
        label=sys.argv[2]
        matches=[n for n in ns if (n.get('content-desc')==label or n.get('text')==label) and n.get('clickable')=='true']
        if len(matches)!=1: raise RuntimeError('Expected one clickable match, found '+str(len(matches)))
        x1,y1,x2,y2=map(int,re.findall(r'\d+',matches[0].get('bounds')))
        adb('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2))
        time.sleep(0.7)  # Allow the route transition before the next observed action.
    elif command in ('text','email','password'):
        focused=[n for n in ns if n.get('focused')=='true' and n.get('class')=='android.widget.EditText']
        if len(focused)!=1: raise RuntimeError('No unique focused text input')
        value=sys.argv[2]
        if command!='text':
            s=json.loads((ROOT/'target/dfoi342-state.json').read_text())
            value=s['users'][int(value)][command]
        adb('shell','input','keyevent','123')
        adb('shell','input','keyevent',*(['67']*120))
        adb('shell','input','text',value.replace(' ','%s'))
    elif command=='back': adb('shell','input','keyevent','4')


if __name__=='__main__':main()
