#!/usr/bin/env python3
"""Black-box Android release UI and sustained VPN smoke QA. No production accounts/proxies.
TV activation uses actual key events, never coordinate taps; phone uses accessible UI bounds.
"""
import argparse, contextlib, http.server, json, os, re, struct, subprocess, threading, time, traceback
from pathlib import Path
from xml.etree import ElementTree as ET

PKG = 'com.kinq.noir.mobile'
MAIN = PKG + '/io.github.romanvht.byedpi.activities.MainActivity'
EVENTS = {'up':19,'down':20,'left':21,'right':22,'center':23,'back':4,'home':3}
STOPPED={'Not connected','Не подключено'}
ACTIVE={'Local engine running','Локальный движок активен'}


def adb(*args, timeout=30, check=True, binary=False):
    p = subprocess.run(['adb', *map(str,args)], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if check and p.returncode:
        raise RuntimeError(f'adb {args!r}: {p.returncode} {p.stderr.decode(errors="replace")} {p.stdout.decode(errors="replace")}')
    return p.stdout if binary else p.stdout.decode(errors='replace').strip()


def shell(*args,**kwargs): return adb('shell',*args,**kwargs)


def bounds(node):
    vals = tuple(map(int,re.findall(r'-?\d+',node.get('bounds',''))))
    return vals if len(vals)==4 else (0,0,0,0)


def center(node):
    a,b,c,d=bounds(node); return ((a+c)//2,(b+d)//2)


def rid(node): return node.get('resource-id','').split('/')[-1]


def id_is(name): return lambda n: rid(n)==name


def text_is(*values): return lambda n: n.get('text','') in values or n.get('content-desc','') in values


def visible(node):
    a,b,c,d=bounds(node); return c>a and d>b


def enabled(node): return node.get('enabled','true')=='true'


def key(k):
    shell('input','keyevent',EVENTS[k]); time.sleep(.2)


class Tree:
    def __init__(self, raw):
        self.raw=raw; self.root=ET.fromstring(raw); self.nodes=list(self.root.iter('node'))
        self.parents={child:parent for parent in self.root.iter() for child in parent}
    def find(self,pred): return next((n for n in self.nodes if visible(n) and pred(n)),None)
    def focus(self):
        focus=next((n for n in self.nodes if n.get('focused')=='true' and visible(n)),None)
        # Android ListView may focus the container while selecting a child row for D-pad activation.
        if focus is not None and focus.get('scrollable')=='true':
            selected=next((n for n in focus.iter('node') if n is not focus and n.get('selected')=='true' and visible(n)),None)
            if selected is not None:return selected
        return focus
    def clickable(self,node):
        while node is not None and node.tag=='node':
            if enabled(node) and (node.get('clickable')=='true' or node.get('focusable')=='true'): return node
            node=self.parents.get(node)
        return None
    def ancestor(self,a,b):
        while b is not None:
            if a is b:return True
            b=self.parents.get(b)
        return False
    def identity(self,node):
        if node is None:return ('no-focus',)
        return (rid(node),node.get('text'),node.get('content-desc'),node.get('class'),bounds(node))
    def matches_focus(self,node,focus):
        if node is None or focus is None:return False
        click=self.clickable(node)
        return focus is node or self.ancestor(node,focus) or (click is not None and focus is click) or (focus.get('clickable')=='true' and self.ancestor(focus,node))


class LocalHttp(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path!='/health':self.send_error(404); return
        payload=b'NOIR_QA_LOCAL_OK\n';self.send_response(200);self.send_header('Content-Length',str(len(payload)));self.send_header('Connection','close');self.end_headers();self.wfile.write(payload)
    def log_message(self,*a): pass


class QA:
    def __init__(self,form,out,seconds):
        self.form=form; self.tv=form=='tv'; self.out=Path(out);self.out.mkdir(parents=True,exist_ok=True)
        self.seconds=seconds;self.result={'form':form,'started':time.time(),'checks':[],'failures':[],'warnings':[],'screens':[],'probe_samples':[],'tv_input':'D-pad only' if self.tv else 'accessible touch targets'}
        self.counter=0; self.monitor=None
    def note(self,name,status='pass',**details):
        r={'name':name,'status':status,**details};self.result['checks'].append(r);print(json.dumps(r,ensure_ascii=False),flush=True)
        if status=='fail':self.result['failures'].append(r)
        if status=='warning':self.result['warnings'].append(r)
    def tree(self):
        for attempt in range(3):
            try:
                shell('uiautomator','dump','--compressed','/sdcard/noirqa.xml',timeout=18)
                raw=adb('exec-out','cat','/sdcard/noirqa.xml',timeout=10,binary=True)
                return Tree(raw)
            except Exception:
                if attempt==2:raise
                time.sleep(.5)
    def capture(self,name,tree=None):
        tree = tree or self.tree();self.counter+=1
        stem=f'{self.counter:03d}-{name}';p=self.out/(stem+'.png')
        png=adb('exec-out','screencap','-p',binary=True,timeout=18)
        if not png.startswith(b'\x89PNG\r\n\x1a\n') or len(png)<1000:raise RuntimeError('Invalid screenshot')
        w,h=struct.unpack('>II',png[16:24]);p.write_bytes(png);(self.out/(stem+'.xml')).write_bytes(tree.raw)
        outside=[{'id':rid(n),'text':n.get('text','')[:80],'bounds':bounds(n)} for n in tree.nodes if n.get('package')==PKG and n.get('clickable')=='true' and (not visible(n) or bounds(n)[0]<0 or bounds(n)[1]<0 or bounds(n)[2]>w or bounds(n)[3]>h)]
        screen={'name':name,'file':p.name,'size':[w,h],'bounds_issues':outside,'focused':tree.identity(tree.focus())}; self.result['screens'].append(screen)
        if outside:self.note('visible-control-bounds:'+name,'fail',details=outside)
        return tree
    def wait(self,pred,seconds=25,desc='element'):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            t=self.tree();n=t.find(pred)
            if n is not None:return t,n
            time.sleep(.4)
        raise AssertionError('Timed out waiting for '+desc)
    def click(self,pred,desc,steps=32):
        if not self.tv:
            for i in range(13):
                t=self.tree();n=t.find(pred)
                if n is not None:
                    n=t.clickable(n) or n; x,y=center(n); shell('input','tap',x,y);time.sleep(.45);return
                # Search both directions; returning to main preserves scroll offset.
                w,h=self.size(); top,bottom=int(h*.25),int(h*.8)
                a,b=(bottom,top) if i<6 else (top,bottom)
                shell('input','swipe',w//2,a,w//2,b,380);time.sleep(.3)
            raise AssertionError('Phone target unavailable: '+desc)
        # Learn reachable focus states. Prefer direct geometry when target visible, use unexplored
        # directional transitions when off-screen. No touch/input injection on TV apart from keyevents.
        transitions={};seen={};last=None
        for i in range(steps):
            t=self.tree();n=t.find(pred);f=t.focus()
            if t.matches_focus(n,f): key('center');return
            ident=t.identity(f);seen[ident]=seen.get(ident,0)+1
            if last is not None: transitions[last]=ident
            order=['down','right','up','left']
            if n is not None and f is not None:
                x,y=center(n);a,b=center(f);dx,dy=x-a,y-b
                major=['right' if dx>0 else 'left','down' if dy>0 else 'up'] if abs(dx)>abs(dy) else ['down' if dy>0 else 'up','right' if dx>0 else 'left']
                order=major+[k for k in order if k not in major]
            # Unexplored transition from current focus first. Otherwise take least visited destination.
            choices=sorted(order,key=lambda k: (0 if (ident,k) not in transitions else 1,seen.get(transitions.get((ident,k)),0),order.index(k)))
            chosen=choices[0];last=(ident,chosen);print('D-pad',desc,ident,chosen,flush=True);key(chosen)
        raise AssertionError('TV target not reachable through D-pad: '+desc)
    def size(self):
        x=re.findall(r'(\d+)x(\d+)',shell('wm','size'));return tuple(map(int,x[-1]))
    def open(self,screen,target):
        self.click(id_is(target),target);t=self.wait(id_is(screen),desc=screen)[0];return t
    def back_main(self):
        for _ in range(4):
            t=self.tree()
            # Main may be scrolled; menu/dialog overlays must first be dismissed.
            if t.find(id_is('noir_about')) is not None or t.find(id_is('status_button_card')) is not None or t.find(id_is('noir_update_button')) is not None:
                if not self.tv and t.find(id_is('status_button_card')) is None:
                    w,h=self.size();shell('input','swipe',w//2,int(h*.22),w//2,int(h*.84),350)
                return
            key('back')
        self.launch(); self.wait(id_is('status_button_card'),desc='main')
    def launch(self):
        output=shell('am','start','-W','-n',MAIN,timeout=25)
        if 'Error:' in output or 'Status: ok' not in output: raise AssertionError('Launch failed: '+output)
        time.sleep(.4)
    def force_restart(self): shell('am','force-stop',PKG);self.launch();self.wait(id_is('status_button_card'),desc='main after process restart')
    def select_first_presentation(self):
        t=self.wait(text_is('Choose your interface','Выберите интерфейс'),desc='first-launch presentation dialog')[0]
        # Verify OS form-factor is recommended; the existing selection must correspond to this emulator.
        wanted=('Android TV / TV box','Android TV / ТВ-приставка') if self.tv else ('Phone / tablet','Телефон / планшет')
        n=t.find(lambda n:any(v in n.get('text','') for v in wanted));
        if n is None:raise AssertionError('Presentation choice missing')
        self.capture('first-presentation-dialog',t)
        if n.get('checked')!='true': self.click(lambda x:any(v in x.get('text','') for v in wanted),'presentation '+self.form)
        self.click(id_is('button1'),'Apply presentation')
        self.wait(id_is('status_button_card'),desc='main after presentation')
        self.assert_form();self.note('first-launch-presentation')
    def assert_form(self):
        t=self.tree(); tv_marker=t.find(lambda n:'ANDROID TV /' in n.get('text',''))
        if self.tv and tv_marker is None:raise AssertionError('Actual TV image did not select TV layout')
        if not self.tv and tv_marker is not None: raise AssertionError('Phone loaded TV layout')
    def settings_theme(self,make_light=True,check_only=False):
        self.click(id_is('settings_button'),'settings')
        label=text_is('Theme','Тема'); self.wait(label,desc='Theme')
        expected=text_is('Light','Светлая') if make_light else text_is('Dark','Темная','Тёмная')
        if check_only:
            self.wait(expected,desc='persisted theme summary');self.capture('persisted-theme-settings');self.note('settings-persistence')
        else:
            self.capture('settings-before-theme-'+('light' if make_light else 'dark'))
            self.click(label,'Theme preference');self.wait(expected,desc='theme choice');self.click(expected,'Theme choice')
            self.wait(label,desc='Theme screen after recreation');self.wait(expected,desc='theme summary after recreation')
            self.capture('settings-'+('light' if make_light else 'dark')); self.note('settings-theme-'+('light' if make_light else 'dark'))
        self.back_main()
    def status(self,expected,seconds=45):
        t,n=self.wait(lambda n:rid(n)=='noir_state' and n.get('text') in expected,seconds,'VPN status '+str(expected));return t
    def start_vpn(self,first=False):
        self.back_main(); self.status(STOPPED)
        self.click(id_is('status_button_card'),'VPN power start')
        if first:
            deadline=time.monotonic()+30
            while time.monotonic()<deadline:
                t=self.tree()
                if t.find(lambda n:rid(n)=='noir_state' and n.get('text') in ACTIVE) is not None:
                    self.note('vpn-system-confirmation','fail',details='Unexpected active VPN before explicit system dialog');break
                # API and TV images vary (com.android.vpndialogs/com.google.android). Require actual VPN dialog package.
                n=t.find(lambda n:'vpndialog' in n.get('package','').lower() and (rid(n)=='button1' or n.get('text','').upper() in {'OK','ALLOW','ПОДКЛЮЧИТЬ','РАЗРЕШИТЬ'}))
                if n is not None:
                    self.capture('vpn-system-confirmation',t)
                    self.click(lambda x:'vpndialog' in x.get('package','').lower() and (rid(x)=='button1' or x.get('text','').upper() in {'OK','ALLOW','ПОДКЛЮЧИТЬ','РАЗРЕШИТЬ'}),'VPN system confirmation');self.note('vpn-system-confirmation');break
                time.sleep(.4)
            else:raise AssertionError('VPN system consent dialog not found')
        t=self.status(ACTIVE,60);self.capture('vpn-active',t)
        conn=shell('dumpsys','connectivity',timeout=15);services=shell('dumpsys','activity','services',PKG,timeout=15)
        if 'ByeDpiVpnService' not in services or not re.search(r'(TRANSPORT_VPN|Transports:\s*VPN|type:\s*VPN|NetworkAgentInfo.*VPN)',conn,re.I):
            self.note('vpn-native-state','fail',details='UI active but Android service/transport could not be corroborated')
        else:self.note('vpn-native-state')
    def stop_vpn(self):
        self.back_main();self.click(id_is('status_button_card'),'VPN power stop');self.status(STOPPED,45);self.note('vpn-stopped')
    def probe(self,stage):
        s=time.monotonic();raw=shell('am','instrument','-w','noir.qa.probe/noir.qa.probe.Probe',timeout=23,check=False)
        ok='qa=NOIR_QA_LOCAL_OK' in raw and 'INSTRUMENTATION_CODE: -1' in raw
        item={'stage':stage,'ok':ok,'ms':round((time.monotonic()-s)*1000),'result':raw[-600:]};self.result['probe_samples'].append(item)
        if not ok:self.note('local-http:'+stage,'fail',details=item)
        else:print(json.dumps(item),flush=True)
        return ok
    def run_step(self,name,fn,critical=False):
        try:fn();self.note(name)
        except Exception as e:
            self.note(name,'fail',details=str(e),traceback=traceback.format_exc(limit=5));
            with contextlib.suppress(Exception):self.capture('FAIL-'+name)
            if critical:raise
            with contextlib.suppress(Exception):self.back_main()
    def screen(self,button,content,label):
        self.back_main(); self.click(id_is(button),label);t=self.wait(id_is(content),desc=label)[0];self.capture(label,t);self.back_main()
    def about(self):
        self.click(id_is('noir_about'),'about logo'); t=self.wait(id_is('button1'),desc='about dialog')[0];self.capture('about-dialog',t);self.click(id_is('button1'),'about OK');self.back_main()
    def diagnostics(self):
        self.click(text_is('More options','Дополнительные параметры','Другие параметры'),'toolbar overflow');
        self.click(text_is('Diagnostics','Диагностика'),'Diagnostics menu');t=self.wait(id_is('button1'),desc='diagnostic dialog')[0];self.capture('diagnostics-dialog',t);key('back');self.back_main()
    def domain_list_dialog(self):
        self.back_main();self.click(id_is('domain_lists_button'),'domain lists');self.wait(id_is('add_new_list_button'),desc='domain lists');self.capture('domain-lists')
        self.click(id_is('add_new_list_button'),'Add list');t=self.wait(id_is('button1'),desc='Add list dialog')[0]; self.capture('domain-lists-add-dialog',t)
        # Cancel without modifying potentially active domain lists.
        self.click(id_is('button2'),'Cancel new list');self.back_main()
    def profile_picker(self):
        self.back_main();self.click(id_is('strategy_button'),'strategy chooser');t=self.wait(text_is('Change strategy','Choose strategy','Сменить стратегию'),desc='strategy picker')[0]
        if not any(rid(x) in {'strategyName','strategyText'} for x in t.nodes):raise AssertionError('No seeded profile choices in picker')
        self.capture('strategy-picker',t);key('back');self.back_main()
    def test_scope(self):
        self.click(id_is('test_proxy_button'),'test tool'); self.wait(id_is('startStopButton'),desc='test screen');self.capture('strategy-test-idle');
        self.click(id_is('startStopButton'),'start test chooser'); t=self.wait(text_is('What should be tested?','Что проверяем?'),desc='scope chooser')[0];self.capture('strategy-test-scope',t);key('back');self.back_main()
        self.note('strategy-test-scope-visible','warning',details='No live provider test triggered; domain-specific bypass and video/voice require real networks.')
    def update_check(self):
        self.back_main();self.click(id_is('noir_update_button'),'Check updates');self.wait(id_is('noir_update_status'),desc='update screen');self.capture('update-check-started')
        deadline=time.monotonic()+75
        while time.monotonic()<deadline:
            t=self.tree();n=t.find(id_is('noir_update_status'));a=t.find(id_is('noir_update_action'))
            if n is not None and a is not None and enabled(a) and t.find(id_is('noir_update_progress')) is None:
                outcome=n.get('text',''); self.capture('update-check-result',t)
                if re.search(r'(latest|current version|up to date|up-to-date|актуальн|свежая|установлена последняя|новых версий нет|новых стабильных обновлений нет|no newer stable updates)',outcome,re.I):self.note('update-check-real-github',status_text=outcome)
                else:self.note('update-check-real-github','fail',status_text=outcome)
                break
            time.sleep(.8)
        else:raise AssertionError('Update check failed to complete or unexpectedly opened installation')
        self.back_main()
    def soak(self):
        # Sustained actual VPN uptime with independent local HTTP sample every 60s,
        # two restart cycles and foreground/background return, each iteration verifies status.
        start=time.monotonic();cycles=0;next_cycle=start+max(60,self.seconds//3);sample=0
        self.start_vpn(first=False)
        while time.monotonic()-start<self.seconds:
            self.status(ACTIVE,20); self.probe('soak-active-'+str(sample));sample+=1
            if time.monotonic()>=next_cycle and cycles<2:
                self.stop_vpn();self.probe('soak-stopped-'+str(cycles));self.start_vpn();cycles+=1; next_cycle+=max(60,self.seconds//3)
            elif sample%3==0:
                key('home');time.sleep(3);self.launch();self.status(ACTIVE,25);self.note('foreground-background-return-'+str(sample))
            elapsed=time.monotonic()-start
            if elapsed<self.seconds:time.sleep(min(55,self.seconds-elapsed))
        self.capture('soak-complete');self.stop_vpn();self.result['soak_seconds']=round(time.monotonic()-start);self.result['soak_restart_cycles']=cycles
        if self.seconds>=600 and cycles<2:self.note('soak-restart-cycles','fail',details='Expected at least two restarts')
    def upgrade(self):
        file=os.getenv('NOIR_QA_UPGRADE_APK'); self.result['signing_mode']=os.getenv('NOIR_QA_SIGNING_MODE','no-upgrade-apk')
        self.settings_theme(make_light=True);self.force_restart();self.settings_theme(check_only=True)
        if not file:self.note('signed-upgrade','warning',details='Production-signed draft not configured; exercised process restart only.');self.settings_theme(make_light=False);return
        self.force_restart();shell('am','force-stop',PKG)
        raw=adb('install','-r',file,timeout=80);assert 'Success' in raw,raw
        info=shell('dumpsys','package',PKG);assert 'versionCode=130' in info and 'versionName=1.3.0' in info,'Installed app does not match signed candidate'
        self.launch();self.wait(id_is('status_button_card'),desc='candidate main after upgrade');self.assert_form()
        # A first-launch dialog after upgrade means app data/presentation was lost.
        t=self.tree();assert t.find(text_is('Choose your interface','Выберите интерфейс')) is None
        self.capture('candidate-upgrade-main',t);self.settings_theme(check_only=True);self.settings_theme(make_light=False);self.note('1.2-to-1.3-upgrade',version='130 / 1.3.0',signing_mode=os.getenv('NOIR_QA_SIGNING_MODE','unknown'))
    def crashes(self):
        logs=adb('logcat','-d','-b','all','-v','threadtime',timeout=25);(self.out/'logcat-app-session.txt').write_text(logs)
        bad=[];lines=logs.splitlines()
        for i,l in enumerate(lines):
            if ('FATAL EXCEPTION' in l or 'Fatal signal' in l or 'ANR in ' in l or 'am_crash' in l or 'am_anr' in l or '>>> '+PKG in l):
                block='\n'.join(lines[max(0,i-2):i+8]);
                if PKG in block:bad.append(block)
        self.note('app-crash-anr-log','fail' if bad else 'pass',matches=bad[:12]);(self.out/'crash-matches.txt').write_text('\n\n'.join(bad))
    def run(self):
        srv=http.server.ThreadingHTTPServer(('127.0.0.1',8998),LocalHttp); threading.Thread(target=srv.serve_forever,daemon=True).start()
        try:
            self.launch();self.select_first_presentation();self.capture('main-dark-default');self.probe('before-vpn')
            self.run_step('settings-and-upgrade',self.upgrade,critical=True)
            self.run_step('about',self.about)
            self.run_step('profile-editor',lambda:self.screen('editor_button','btn_clear','profile-editor'))
            self.run_step('profile-picker',self.profile_picker)
            self.run_step('domain-lists',self.domain_list_dialog)
            self.run_step('strategy-test-ui',self.test_scope)
            self.run_step('telegram-proxy-ui',lambda:self.screen('telegram_proxy_button','telegram_scan','telegram-proxy'))
            self.run_step('diagnostics',self.diagnostics)
            self.run_step('updater',self.update_check)
            self.start_vpn(first=True);self.probe('first-active-vpn');self.stop_vpn();self.probe('after-first-vpn')
            self.run_step('sustained-vpn',self.soak,critical=True)
            self.probe('final-stopped');self.capture('main-final')
        except Exception as e:
            self.note('critical-run','fail',details=str(e),traceback=traceback.format_exc(limit=8));
            with contextlib.suppress(Exception):self.capture('FAIL-critical')
        finally:
            with contextlib.suppress(Exception):self.crashes()
            srv.shutdown();srv.server_close();self.result['elapsed_seconds']=round(time.time()-self.result['started']);self.result['passed']=not self.result['failures'];(self.out/'result.json').write_text(json.dumps(self.result,ensure_ascii=False,indent=2)); print(json.dumps({'passed':self.result['passed'],'failures':len(self.result['failures']),'warnings':len(self.result['warnings']),'screens':len(self.result['screens']),'elapsed':self.result['elapsed_seconds']},ensure_ascii=False),flush=True)
        return self.result['passed']

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--form',choices=['phone','tv'],required=True);parser.add_argument('--seconds',type=int,default=900);parser.add_argument('--out',required=True);args=parser.parse_args();raise SystemExit(0 if QA(args.form,args.out,args.seconds).run() else 1)
