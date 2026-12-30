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
        if focus is not None and (focus.get('scrollable')=='true' or focus.get('class') in {'android.widget.ListView','androidx.appcompat.app.AlertController$RecycleListView'} or rid(focus)=='select_dialog_listview'):
            selected=next((n for n in focus.iter('node') if n is not focus and n.get('selected')=='true' and visible(n)),None)
            if selected is not None:return selected
        return focus
    def clickable(self,node):
        # Never activate the whole ListView for a child row. A tap at the list centre would
        # choose its middle row, and TV focus on the list container is not row focus.
        original=node
        while node is not None and node.tag=='node':
            if node is not original and (node.get('scrollable')=='true' or node.get('class') in {'android.widget.ListView','androidx.recyclerview.widget.RecyclerView'} or rid(node)=='select_dialog_listview'):
                return None
            if enabled(node) and (node.get('clickable')=='true' or node.get('focusable')=='true'): return node
            node=self.parents.get(node)
        return None
    def list_rows(self):
        parent=self.find(id_is('select_dialog_listview'))
        if parent is None:return parent,[]
        # Dialog ListPreference is single-choice. Use real checkable row identity, not
        # a background summary or the center coordinates of the entire ListView.
        return parent,[n for n in parent.iter('node') if n is not parent and visible(n) and rid(n)=='text1' and n.get('checkable')=='true']
    def preference_summary(self,label):
        title=self.find(lambda n:rid(n)=='title' and label(n))
        row=self.ancestor_match(title,lambda n:n.get('clickable')=='true') if title is not None else None
        if row is None:return None
        return next((n.get('text','') for n in row.iter('node') if rid(n)=='summary' and visible(n)),None)
    def ancestor_match(self,node,pred):
        while node is not None and node.tag=='node':
            if pred(node):return node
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
        is_collection=focus.get('scrollable')=='true' or focus.get('class') in {'android.widget.ListView','androidx.recyclerview.widget.RecyclerView'} or rid(focus)=='select_dialog_listview'
        return focus is node or self.ancestor(node,focus) or (click is not None and focus is click) or (not is_collection and focus.get('clickable')=='true' and self.ancestor(focus,node))


class LocalHttp(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path!='/health':self.send_error(404); return
        payload=b'NOIR_QA_LOCAL_OK\n';self.send_response(200);self.send_header('Content-Length',str(len(payload)));self.send_header('Connection','close');self.end_headers();self.wfile.write(payload)
    def log_message(self,*a): pass


class QA:
    def __init__(self,form,out,seconds,suite='full'):
        self.form=form; self.tv=form=='tv'; self.suite=suite; self.out=Path(out);self.out.mkdir(parents=True,exist_ok=True)
        self.seconds=seconds;self.result={'form':form,'suite':suite,'started':time.time(),'checks':[],'failures':[],'warnings':[],'screens':[],'probe_samples':[],'tv_input':'D-pad only' if self.tv else 'accessible touch targets'}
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
    def click(self,pred,desc,steps=32,activate=True):
        if not self.tv:
            if not activate:raise ValueError('Focus-only method is for TV D-pad')
            for i in range(13):
                t=self.tree();n=t.find(pred)
                if n is not None:
                    target=t.clickable(n); target=n if target is None else target; x,y=center(target); shell('input','tap',x,y);time.sleep(.45);return
                # Search both directions; returning to main preserves scroll offset.
                w,h=self.size(); top,bottom=int(h*.25),int(h*.8)
                a,b=(bottom,top) if i<6 else (top,bottom)
                shell('input','swipe',w//2,a,w//2,b,380);time.sleep(.3)
            raise AssertionError('Phone target unavailable: '+desc)
        # Learn reachable focus states. Prefer direct geometry when target visible, use unexplored
        # directional transitions when off-screen. No touch/input injection on TV apart from keyevents.
        transitions={};seen={};last=None;trace=[]
        for i in range(steps):
            t=self.tree();n=t.find(pred);f=t.focus()
            if t.matches_focus(n,f):
                if activate:key('center')
                return
            ident=t.identity(f);seen[ident]=seen.get(ident,0)+1
            if last is not None: transitions[last]=ident
            order=['down','right','up','left']
            if n is not None and f is not None:
                x,y=center(n);a,b=center(f);dx,dy=x-a,y-b
                major=['right' if dx>0 else 'left','down' if dy>0 else 'up'] if abs(dx)>abs(dy) else ['down' if dy>0 else 'up','right' if dx>0 else 'left']
                order=major+[k for k in order if k not in major]
            # Unexplored transition from current focus first. Otherwise take least visited destination.
            choices=sorted(order,key=lambda k: (0 if (ident,k) not in transitions else 1,seen.get(transitions.get((ident,k)),0),order.index(k)))
            chosen=choices[0];last=(ident,chosen);trace.append({'focus':ident,'direction':chosen});print('D-pad',desc,ident,chosen,flush=True);key(chosen)
        trace_name=re.sub(r'[^a-zA-Z0-9_-]+','-',desc)[:80]
        (self.out/('dpad-fail-'+trace_name+'.json')).write_text(json.dumps(trace,ensure_ascii=False,indent=2))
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
    def read_theme(self):
        label=text_is('Theme','Тема'); deadline=time.monotonic()+15
        while time.monotonic()<deadline:
            t=self.tree(); actual=t.preference_summary(label)
            if t.find(id_is('select_dialog_listview')) is None and actual is not None:return t,actual
            time.sleep(.4)
        raise AssertionError('Could not read real Theme preference row summary')
    def wait_theme(self,expected,seconds=25):
        deadline=time.monotonic()+seconds; last=None
        while time.monotonic()<deadline:
            t=self.tree(); last=t.preference_summary(text_is('Theme','Тема'))
            if t.find(id_is('select_dialog_listview')) is None and last in expected:return t,last
            time.sleep(.4)
        raise AssertionError(f'Theme row summary did not become {expected}; observed {last!r}')
    def choose_dialog_row(self,expected,desc):
        # The modal has actual android:id/text1 CheckedTextView rows. The phone must tap
        # the chosen row itself, not its parent ListView (middle item would be activated).
        # TV must observe the exact selected/focused row before pressing CENTER.
        t=self.tree(); parent,rows=t.list_rows()
        if parent is None or not rows:raise AssertionError('Expected single-choice modal list is not visible: '+desc)
        print('Dialog rows',[(n.get('text'),n.get('checked'),n.get('selected'),bounds(n)) for n in rows],flush=True)
        target=next((x for x in rows if x.get('text') in expected),None)
        if target is None:raise AssertionError(f'Exact requested option missing: {expected}')
        if target.get('checked')=='true':
            self.capture(desc+'-already-checked',t);key('back');return
        if not self.tv:
            self.capture(desc+'-target-before-tap',t);shell('input','tap',*center(target));time.sleep(.65);return
        for i in range(10):
            t=self.tree();parent,rows=t.list_rows()
            if parent is None or not rows:raise AssertionError('Modal disappeared before selecting target')
            target=next((x for x in rows if x.get('text') in expected),None)
            if target is None:raise AssertionError('Target row disappeared')
            # ListView is often not scrollable for three choices but reports selected="true"
            # on the currently D-pad-highlighted child, as observed in the real TV hierarchy.
            focus=t.focus(); selected=next((n for n in rows if n.get('selected')=='true' or n.get('focused')=='true'),None)
            list_focused=parent.get('focused')=='true' or (focus is not None and t.ancestor(parent,focus))
            if list_focused and selected is target:
                self.capture(desc+'-exact-dpad-focus',t);key('center');return
            if not list_focused:
                # Dialogue action buttons may have focus. Navigate up to the list, no tap fallback.
                key('up');continue
            if selected is None:
                # Some Android TV ListViews only expose a checked item until the first key movement.
                # Use checked as direction hint but never press CENTER before selected is observed.
                selected=next((n for n in rows if n.get('checked')=='true'),None)
                if selected is None or selected is target:
                    key('down' if rows.index(target)==0 else 'up');continue
            key('down' if rows.index(selected)<rows.index(target) else 'up')
        raise AssertionError('Exact requested D-pad dialog row was not confirmed; no arbitrary row activated')
    def settings_theme(self,make_light=True,check_only=False,expected_values=None):
        self.back_main(); self.click(id_is('settings_button'),'settings')
        label=text_is('Theme','Тема'); self.wait(label,desc='Theme')
        expected=tuple(expected_values) if expected_values is not None else (('Light','Светлая') if make_light else ('Dark','Темная','Тёмная'))
        name='light' if make_light else 'dark'
        if check_only:
            t,actual=self.wait_theme(expected);self.capture('persisted-theme-settings',t);self.note('settings-persistence',value=actual)
        else:
            t,before=self.read_theme(); self.capture('settings-before-theme-'+name,t)
            if before not in expected:
                self.click(label,'Theme preference')
                t,_=self.wait(id_is('select_dialog_listview'),desc='Theme single-choice modal')
                self.capture('theme-'+name+'-dialog-open',t)
                try:self.choose_dialog_row(expected,'theme-'+name)
                except Exception:
                    with contextlib.suppress(Exception):self.capture('theme-'+name+'-dialog-selection-failed')
                    raise
                with contextlib.suppress(Exception):self.capture('theme-'+name+'-immediately-after-selection')
            t,actual=self.wait_theme(expected);self.capture('settings-'+name,t);self.note('settings-theme-'+name,before=before,after=actual)
        self.back_main();return actual
    def observe_current_theme(self):
        self.back_main();self.click(id_is('settings_button'),'settings');t,actual=self.read_theme();self.capture('theme-observed-for-upgrade',t);self.back_main();return actual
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
    def dashboard_settings(self):
        self.back_main()
        self.click(id_is('noir_more_button'),'dashboard More',steps=52)
        t=self.wait(text_is('Customize dashboard','Настроить экран'),desc='dashboard More routes')[0]
        self.capture('dashboard-more-menu',t)
        self.click(text_is('Customize dashboard','Настроить экран'),'dashboard customization',steps=40)
        return self.wait(id_is('noir_dashboard_mode_simple'),desc='dashboard customization mode')[0]
    def dashboard_layout(self):
        # Actual candidate, not the old stable APK used as upgrade baseline. TV uses only D-pad.
        self.back_main()
        self.click(id_is('noir_more_button'),'mandatory More access',steps=52,activate=False) if self.tv else self.wait(id_is('status_button_card'),desc='status remains')
        t=self.dashboard_settings()
        assert t.find(id_is('noir_dashboard_mode_simple')).get('checked')=='true', 'Default must be simple'
        self.capture('dashboard-simple',t)
        self.click(id_is('noir_dashboard_mode_custom'),'custom dashboard mode',steps=52)
        self.click(id_is('noir_dashboard_opt_telegram'),'show Telegram card',steps=52)
        self.click(id_is('button1'),'apply dashboard',steps=52)
        self.force_restart();self.assert_form()
        t=self.dashboard_settings()
        assert t.find(id_is('noir_dashboard_mode_custom')).get('checked')=='true', 'Custom mode must survive restart'
        if self.tv:self.click(id_is('noir_dashboard_opt_telegram'),'focus persisted Telegram option',steps=52,activate=False)
        else:
            # Option may be below the scroll viewport; find it by scrolling, not tapping arbitrary rows.
            for i in range(10):
                t=self.tree()
                if t.find(id_is('noir_dashboard_opt_telegram')) is not None:break
                w,h=self.size();shell('input','swipe',w//2,int(h*.75),w//2,int(h*.35),380)
        t=self.tree();n=t.find(id_is('noir_dashboard_opt_telegram'))
        assert n is not None and n.get('checked')=='true', 'Custom selected card must survive restart'
        self.capture('dashboard-custom-persisted',t);key('back')
        self.screen('telegram_proxy_button','telegram_scan','dashboard-custom-telegram')
        # Hidden tools remain accessible, not disabled. Open without requesting actual provider traffic.
        self.click(id_is('noir_more_button'),'More hidden service diagnostics',steps=52)
        self.click(text_is('YouTube and Discord diagnostics','Диагностика YouTube и Discord'),'hidden diagnostics route',steps=52)
        self.wait(id_is('noirServiceYouTube'),desc='hidden diagnostics screen');self.capture('dashboard-hidden-diagnostics');self.back_main()
        self.dashboard_settings();self.click(id_is('button3'),'reset dashboard presentation only',steps=52)
        self.force_restart();t=self.dashboard_settings()
        assert t.find(id_is('noir_dashboard_mode_simple')).get('checked')=='true', 'Reset must persist default simple'
        self.capture('dashboard-reset-simple',t)
        # Exercise every existing detailed test in the explicit Advanced mode; do not make
        # old controls inaccessible or remove existing D-pad/diagnostic assertions.
        self.click(id_is('noir_dashboard_mode_advanced'),'advanced dashboard',steps=52)
        self.click(id_is('button1'),'apply advanced dashboard',steps=52)
        self.force_restart();t=self.dashboard_settings()
        assert t.find(id_is('noir_dashboard_mode_advanced')).get('checked')=='true', 'Advanced must persist'
        key('back');self.back_main();self.capture('dashboard-advanced')
    def about(self):
        self.click(id_is('noir_about'),'about logo'); t=self.wait(id_is('button1'),desc='about dialog')[0];self.capture('about-dialog',t);self.click(id_is('button1'),'about OK');self.back_main()
    def diagnostics(self):
        self.back_main()
        overflow=text_is('More options','Дополнительные параметры','Другие параметры')
        if self.tv:
            # New TV layout provides an explicit Diagnostics button inside the ScrollView, so
            # D-pad-only remotes need not reach the platform overflow outside it. Test route
            # via power UP, also the About LEFT route as a fallback, without toggling power.
            self.click(id_is('status_button_card'),'focus power without toggling',activate=False,steps=40)
            t=self.tree();direct=id_is('noir_diagnostics_button')
            if t.find(direct) is None:
                self.click(id_is('noir_about'),'navigate to About below toolbar',activate=False,steps=24)
                t=self.tree()
            if t.find(direct) is not None:
                if t.matches_focus(t.find(id_is('status_button_card')),t.focus()):
                    key('up');t=self.tree();self.capture('tv-diagnostics-power-up-focus',t)
                else:
                    key('left');t=self.tree();self.capture('tv-diagnostics-about-left-focus',t)
                if not t.matches_focus(t.find(direct),t.focus()):self.click(direct,'dedicated TV Diagnostics',steps=32,activate=False)
                t=self.tree()
                if not t.matches_focus(t.find(direct),t.focus()):raise AssertionError('Dedicated TV Diagnostics button not actually focused')
                self.capture('tv-diagnostics-button-focused',t);key('center')
                t=self.wait(id_is('button1'),desc='diagnostic dialog via dedicated TV button')[0]
                self.capture('diagnostics-dialog',t);key('back');self.back_main();return
            # Old builds lack the dedicated button. Try the suspected overflow route with
            # captured Up transitions rather than claiming success from an unavailable shortcut.
            self.capture('tv-about-focused-below-toolbar',t)
            try:
                for i in range(4):
                    key('up');t=self.tree();self.capture('tv-toolbar-up-'+str(i+1),t)
                    if t.matches_focus(t.find(overflow),t.focus()):break
                if not t.matches_focus(t.find(overflow),t.focus()):
                    self.click(overflow,'toolbar overflow exhaustive focus search',steps=52,activate=False)
                t=self.tree()
                if not t.matches_focus(t.find(overflow),t.focus()): raise AssertionError('Overflow not actually focused')
                self.capture('tv-toolbar-overflow-focused',t);key('center')
            except Exception:
                with contextlib.suppress(Exception):self.capture('tv-toolbar-overflow-not-reachable')
                raise
        else:self.click(overflow,'toolbar overflow')
        t=self.wait(text_is('Diagnostics','Диагностика'),desc='Diagnostics menu')[0];self.capture('diagnostics-menu-open',t)
        self.click(text_is('Diagnostics','Диагностика'),'Diagnostics menu');t=self.wait(id_is('button1'),desc='diagnostic dialog')[0];self.capture('diagnostics-dialog',t);key('back');self.back_main()
    def service_diagnostics(self):
        # The main-screen button is reachable using D-pad without the platform overflow.
        # Test route refusal while the engine is halted; no live provider traffic.
        self.back_main()
        if self.tv:
            self.click(id_is('noir_update_button'),'focus update before service diagnostics',steps=52,activate=False)
            key('down')
        self.click(id_is('noir_service_diagnostics_button'),'service diagnostics',steps=50)
        self.wait(id_is('noirServiceYouTube'),desc='YouTube diagnostic control')
        self.capture('service-diagnostics-ui')
        # Independent comparison labels are keyboard/remote accessible and do not start a check.
        self.click(id_is('noirDiagnosticSlotB'),'comparison label B',steps=40)
        t=self.tree()
        assert t.find(id_is('noirDiagnosticSlotB')).get('checked')=='true', 'B was not selected'
        self.capture('service-diagnostics-label-b',t)
        self.click(id_is('noirDiagnosticSlotA'),'comparison label A',steps=40)
        t=self.tree()
        assert t.find(id_is('noirDiagnosticSlotA')).get('checked')=='true', 'A was not selected'
        self.capture('service-diagnostics-label-a',t)
        self.note('diagnostics-comparison-labels','pass',details='A/B selected manually without starting checks or switching network.')
        if self.tv:self.click(id_is('noirServiceDiscord'),'Discord control focus',steps=30,activate=False)
        else:self.wait(id_is('noirServiceDiscord'),desc='Discord diagnostic control')
        t=self.tree(); baseline=t.find(id_is('noirServiceBaseline'))
        if baseline is None: raise AssertionError('Explicit direct baseline checkbox absent')
        if baseline.get('checked')=='true':self.click(id_is('noirServiceBaseline'),'disable direct baseline')
        self.click(id_is('noirServiceYouTube'),'check unknown engine without fallback')
        self.wait(lambda n:rid(n)=='noirServiceStatus' and ('not confirmed' in n.get('text','').lower() or 'не подтверждён' in n.get('text','').lower()),desc='no active engine route refusal')
        t=self.capture('service-diagnostics-no-route')
        for control in ('noirRetryYouTube','noirRetryDiscord','noirExportReport','noirClearHistory'):
            node=t.find(id_is(control))
            if node is not None:assert not enabled(node), f'{control} was enabled without a saved result'
        key('back');self.back_main()
        self.note('separate-service-controls','pass',details='No live provider request; unknown engine route is refused.')
    def strategy_catalog(self):
        # Dedicated focusable control; no toolbar overflow dependency on a TV remote.
        self.back_main()
        if self.tv:
            self.click(id_is('noir_service_diagnostics_button'),'focus diagnostics before strategy catalogue',steps=52,activate=False)
            key('down')
            t=self.tree()
            if not t.matches_focus(t.find(id_is('noir_strategy_catalog_button')),t.focus()):
                self.click(id_is('noir_strategy_catalog_button'),'focus strategy catalogue',steps=52,activate=False)
            t=self.tree()
            assert t.matches_focus(t.find(id_is('noir_strategy_catalog_button')),t.focus()), 'Strategy catalogue D-pad focus missing'
            self.capture('tv-strategy-catalog-focused',t);key('center')
        else:self.click(id_is('noir_strategy_catalog_button'),'strategy catalogue button')
        t=self.wait(id_is('button1'),desc='strategy catalogue dialog')[0]
        self.capture('strategy-catalog-dialog',t)
        if t.find(text_is('The signed catalogue has not been published yet. Existing strategies are unchanged.','Подписанный каталог ещё не опубликован. Существующие стратегии сохранены.')) is not None:
            self.note('strategy-catalog-unpublished','pass',details='No production key; bundled strategies retained, no network request.')
            self.click(id_is('button1'),'dismiss unpublished catalogue')
        else:
            assert t.find(text_is('Check catalogue','Проверить каталог')) is not None, 'Expected signed check control'
            self.click(id_is('button2'),'decline catalogue check')
        self.back_main()
    def domain_list_dialog(self):
        self.back_main();self.click(id_is('domain_lists_button'),'domain lists');self.wait(id_is('add_new_list_button'),desc='domain lists');self.capture('domain-lists')
        self.click(id_is('add_new_list_button'),'Add list');t=self.wait(id_is('button1'),desc='Add list dialog')[0]; self.capture('domain-lists-add-dialog',t)
        modal=lambda tree:tree.find(id_is('button2')) is not None and tree.find(lambda n:rid(n)=='alertTitle' and n.get('text') in {'Add new list','Добавить список'}) is not None
        if self.tv:
            # Actual API31/API36 TV screenshots show the soft keyboard has the D-pad while the
            # app hierarchy still reports EditText focused. BACK is the remote-native IME exit.
            # It may instead cancel the whole dialog on another IME; distinguish explicitly.
            f=t.focus()
            if f is not None and f.get('class')=='android.widget.EditText':
                # Record real OS IME state where available, but don't depend on OS-specific field names.
                with contextlib.suppress(Exception):
                    im=shell('dumpsys','input_method',timeout=12);(self.out/'domain-list-ime-before.txt').write_text(im)
                key('back');t=self.tree();self.capture('tv-domain-after-ime-back',t)
            if modal(t):
                try:
                    self.click(id_is('button2'),'Cancel new list after IME dismissed',steps=14)
                    t=self.tree();self.capture('tv-domain-after-button-cancel',t)
                    if modal(t):raise AssertionError('Cancel button did not dismiss modal')
                    self.note('tv-domain-explicit-cancel-button',method='D-pad focus and CENTER after keyboard dismissal')
                except Exception as e:
                    # No masking: explicit button navigation still failed. Report independently,
                    # then check the normal remote Back path so functional cancel isn't lost.
                    self.note('tv-domain-explicit-cancel-button','warning',details=str(e))
                    key('back');t=self.tree();self.capture('tv-domain-remote-back-cancel',t)
                    if modal(t):raise AssertionError('Remote Back failed to cancel list dialog after IME dismissal')
                    self.note('tv-domain-remote-cancel',method='BACK',details='Cancel-button D-pad reachability not established')
            else:self.note('tv-domain-remote-cancel',method='BACK',details='Android dismissed modal from EditText/IME state')
            self.wait(id_is('add_new_list_button'),desc='domain list screen after cancel')
        else:
            self.click(id_is('button2'),'Cancel new list'); self.wait(id_is('add_new_list_button'),desc='domain list screen after cancel')
        self.back_main()
    def profile_picker(self):
        self.back_main();self.click(id_is('strategy_button'),'strategy chooser');t=self.wait(text_is('Change strategy','Choose strategy','Сменить стратегию'),desc='strategy picker')[0]
        if not any(rid(x) in {'strategyName','strategyText'} for x in t.nodes):raise AssertionError('No seeded profile choices in picker')
        self.capture('strategy-picker',t);key('back');self.back_main()
    def test_scope(self):
        self.click(id_is('test_proxy_button'),'test tool'); self.wait(id_is('startStopButton'),desc='test screen');self.capture('strategy-test-idle');
        self.click(id_is('startStopButton'),'start test chooser'); t=self.wait(text_is('What should be tested?','Что проверяем?'),desc='scope chooser')[0];self.capture('strategy-test-scope',t);key('back');self.back_main()
        self.note('strategy-test-scope-visible','warning',details='No live provider test triggered; domain-specific bypass and video/voice require real networks.')
    def action_journal_filters(self):
        # The updater just recorded a real result. No new external request, no data
        # injection and no clear button is activated. Phone touches, TV D-pad only.
        self.click(id_is('noir_update_action_history'),'action journal from updater',steps=52)
        self.wait(text_is('Action journal','Журнал действий'),desc='action journal')
        def counts(category):
            t=self.tree()
            n=t.find(lambda x: re.search(r'(?:All|Updates|Diagnostics|Все|Обновления|Диагностика): (?:showing|показано) [0-9]+ (?:of|из) [0-9]+',x.get('text','')) is not None)
            assert n is not None,'No action journal summary'
            match=re.search(r'(All|Updates|Diagnostics|Все|Обновления|Диагностика): (?:showing|показано) ([0-9]+) (?:of|из) ([0-9]+)',n.get('text',''))
            assert match and match.group(1) in category,'Unexpected filter summary'
            return int(match.group(2)),int(match.group(3))
        shown,total=counts(('All','Все'));assert 1<=total<=24 and shown==total
        self.capture('journal-all')
        self.click(id_is('button2'),'journal filter')
        _,rows=self.tree().list_rows()
        options={}
        for row in rows:
            match=re.fullmatch(r'(All|Updates|Diagnostics|Все|Обновления|Диагностика) \(([0-9]+)\)',row.get('text',''))
            if match:options[match.group(1)]=(row.get('text'),int(match.group(2)))
        def option(*names):
            return next(options[name] for name in names if name in options)
        all_label,all_count=option('All','Все')
        update_label,update_count=option('Updates','Обновления')
        diag_label,diag_count=option('Diagnostics','Диагностика')
        assert all_count==total and update_count>=1 and update_count+diag_count==total
        self.choose_dialog_row((diag_label,),'journal-diagnostics')
        self.wait(text_is('Action journal','Журнал действий'),desc='filtered journal')
        assert counts(('Diagnostics','Диагностика'))==(diag_count,total)
        self.capture('journal-diagnostics')
        self.click(id_is('button2'),'journal filter again')
        self.choose_dialog_row((update_label,),'journal-updates')
        self.wait(text_is('Action journal','Журнал действий'),desc='updates journal')
        assert counts(('Updates','Обновления'))==(update_count,total)
        self.capture('journal-updates')
        self.click(id_is('button2'),'journal filter back to all')
        self.choose_dialog_row((all_label,),'journal-all-return')
        self.wait(text_is('Action journal','Журнал действий'),desc='all journal')
        assert counts(('All','Все'))==(total,total)
        self.click(id_is('button1'),'close action journal')
        self.wait(id_is('noir_update_status'),desc='updater after journal')
        self.note('action-journal-real-filter-counts',total=total,updates=update_count,diagnostics=diag_count)
    def update_check(self):
        self.back_main();self.click(id_is('noir_update_button'),'Check updates');self.wait(id_is('noir_update_status'),desc='update screen');self.capture('update-check-started')
        attempts=[]
        for retry in range(3):
            deadline=time.monotonic()+80
            while time.monotonic()<deadline:
                t=self.tree();n=t.find(id_is('noir_update_status'));a=t.find(id_is('noir_update_action'))
                if n is not None and a is not None and enabled(a) and t.find(id_is('noir_update_progress')) is None:
                    outcome=n.get('text',''); self.capture('update-check-result-attempt-'+str(retry+1),t);attempts.append(outcome)
                    if re.search(r'(latest|current version|up to date|up-to-date|актуальн|свежая|установлена последняя|новых версий нет|новых стабильных обновлений нет|no newer stable updates)',outcome,re.I):
                        self.note('update-check-real-github',status_text=outcome,attempts=attempts)
                        self.action_journal_filters()
                        self.back_main();return
                    action=a.get('text','')
                    retryable=bool(re.search(r'(could not connect to github|check your connection|try again|retry|не удалось подключиться|проверьте соединение|повторите)',outcome,re.I))
                    # An unexpected available update/install state must never be clicked silently.
                    if not retryable or not re.search(r'(check for updates|проверить обновления)',action,re.I):
                        self.note('update-check-real-github','fail',status_text=outcome,attempts=attempts,details='Not an expected retryable network result')
                        self.back_main();return
                    self.note('update-check-network-retryable','warning',status_text=outcome,attempt=retry+1,action=action)
                    break
                time.sleep(.8)
            else:raise AssertionError('Update check failed to complete or unexpectedly opened installation')
            if retry<2:
                time.sleep(8+retry*5);self.click(id_is('noir_update_action'),'Retry check GitHub '+str(retry+2));time.sleep(.8)
        self.note('update-check-real-github','fail',status_text=attempts[-1],attempts=attempts,details='Graceful retryable network error; real release metadata accessibility unresolved after three attempts')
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
        baseline_theme=None
        if file:
            info=shell('dumpsys','package',PKG)
            assert 'versionCode=139' in info and 'versionName=1.3.9' in info, 'Expected installed stable 1.3.9 upgrade baseline'
        # Theme is a separate QA assertion. A failure is preserved but must not prevent
        # upgrading and testing the rest of the app when it remains usable.
        try: baseline_theme=self.settings_theme(make_light=True)
        except Exception as e:
            self.note('settings-theme-light','fail',details=str(e),traceback=traceback.format_exc(limit=5))
            with contextlib.suppress(Exception):self.capture('FAIL-theme-light')
            self.force_restart()
            try: baseline_theme=self.observe_current_theme()
            except Exception as recovery:
                self.note('observe-baseline-theme','fail',details=str(recovery));self.force_restart()
        self.force_restart();self.assert_form()
        if baseline_theme is not None:
            self.run_step('theme-process-restart-persistence',lambda:self.settings_theme(check_only=True,expected_values=(baseline_theme,)))
        else:self.note('theme-process-restart-persistence','fail',details='No reliable baseline theme value was observable')
        if not file:
            self.note('signed-upgrade','warning',details='No candidate upgrade APK configured; exercised process restart only.')
            self.run_step('restore-dark-theme',lambda:self.settings_theme(make_light=False)); self.force_restart();return
        # APK upgrade and successful candidate launch are release gate checks. Do not exercise
        # remaining screens on the old version if candidate installation or presentation fails.
        self.force_restart();shell('am','force-stop',PKG)
        raw=adb('install','-r',file,timeout=80);assert 'Success' in raw,raw
        info=shell('dumpsys','package',PKG);assert 'versionCode=140' in info and 'versionName=1.4.0' in info,'Installed app does not match signed candidate'
        self.launch();self.wait(id_is('status_button_card'),desc='candidate main after upgrade');self.assert_form()
        t=self.tree();assert t.find(text_is('Choose your interface','Выберите интерфейс')) is None
        assert t.find(text_is('ANDROID TV / 1.4.0' if self.tv else 'MOBILE / 1.4.0')) is not None, 'Dashboard version does not match APK version'
        self.capture('candidate-upgrade-main',t);self.note('1.3.9-to-1.4.0-upgrade',version='140 / 1.4.0',signing_mode=os.getenv('NOIR_QA_SIGNING_MODE','unknown'))
        if baseline_theme is not None:
            self.run_step('theme-upgrade-persistence',lambda:self.settings_theme(check_only=True,expected_values=(baseline_theme,)))
        else:self.note('theme-upgrade-persistence','fail',details='No reliable baseline theme value was observable')
        self.run_step('restore-dark-theme',lambda:self.settings_theme(make_light=False))
        self.force_restart();self.assert_form()
    def targeted_retry(self):
        file=os.getenv('NOIR_QA_UPGRADE_APK'); self.result['signing_mode']=os.getenv('NOIR_QA_SIGNING_MODE','no-upgrade-apk')
        # Targeted troubleshooting is not evidence of full candidate qualification.
        if file:
            shell('am','force-stop',PKG);raw=adb('install','-r',file,timeout=80);assert 'Success' in raw,raw
        info=shell('dumpsys','package',PKG);assert 'versionCode=140' in info and 'versionName=1.4.0' in info
        self.launch();self.wait(id_is('status_button_card'),desc='candidate main for targeted checks');self.assert_form();self.capture('targeted-candidate-main')
        self.note('targeted-candidate-identity',version='140 / 1.4.0')
        self.run_step('dashboard-layout',self.dashboard_layout,critical=True)
        if self.tv:
            self.run_step('domain-lists',self.domain_list_dialog)
            # Reproduce prior focus state after coming back from the Telegram screen.
            self.run_step('position-from-telegram',lambda:self.screen('telegram_proxy_button','telegram_scan','telegram-before-diagnostics'))
            self.run_step('diagnostics',self.diagnostics)
        else:self.run_step('updater',self.update_check)
        self.run_step('service-diagnostics',self.service_diagnostics)
        self.run_step('strategy-catalog',self.strategy_catalog)
        self.note('targeted-regression-only','warning',details='No VPN soak repeated; this run establishes only listed regression checks. Full 1.4.0 qualification is required.')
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
            if self.suite=='targeted-retry':self.targeted_retry()
            else:
                self.run_step('settings-and-upgrade',self.upgrade,critical=True)
                self.run_step('dashboard-layout',self.dashboard_layout,critical=True)
                self.run_step('about',self.about)
                self.run_step('profile-editor',lambda:self.screen('editor_button','btn_clear','profile-editor'))
                self.run_step('profile-picker',self.profile_picker)
                self.run_step('domain-lists',self.domain_list_dialog)
                self.run_step('strategy-test-ui',self.test_scope)
                self.run_step('telegram-proxy-ui',lambda:self.screen('telegram_proxy_button','telegram_scan','telegram-proxy'))
                self.run_step('diagnostics',self.diagnostics)
                self.run_step('service-diagnostics',self.service_diagnostics)
                self.run_step('strategy-catalog',self.strategy_catalog)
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
    parser=argparse.ArgumentParser();parser.add_argument('--form',choices=['phone','tv'],required=True);parser.add_argument('--seconds',type=int,default=900);parser.add_argument('--out',required=True);parser.add_argument('--suite',choices=['full','targeted-retry'],default='full');args=parser.parse_args();raise SystemExit(0 if QA(args.form,args.out,args.seconds,args.suite).run() else 1)
