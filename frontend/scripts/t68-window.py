"""T68 responsive QA on a real Electron renderer. No build, CDP attachment to user sessions or real server.

Windows, Python Playwright + Node; --package is an extracted T67-or-newer package (code/JRE only).
Use --jar to specify the original T67 Komga jar, --dist to test another built renderer. --out must be fresh.
"""
import argparse
import base64
import hashlib
import json
import os
import queue
import re
import shutil
import struct
import subprocess
import tempfile
import threading
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[2]
SIZES = {390: 844, 576: 1024, 1463: 823, 1920: 1080}
SID = '4508733312114627536'
PIN = '10f6a425b91a77c6e391024067234220e1f0f71b97b1b9dba6b61665cf46b093'
# Reuse T67's authenticated loopback service verbatim; only hand the ephemeral key to the driver over a pipe.
FIX = """const {startFixture, series, book}=require(process.argv[1]); (async()=>{const s=await startFixture();
console.log(JSON.stringify({address:s.origin+'/key',key:s.key,title:series.metadata.title,chapter:book.metadata.title}));
process.stdin.resume();process.stdin.on('end',async()=>{await s.stop(); console.log(JSON.stringify({bad:s.violations.length,
traffic:s.ledger.map(e=>[e.method,e.resource,e.auth,e.status,e.results??null,e.term??null])}));});})();"""


@contextmanager
def window(args, kind):
    parent = ROOT/'build/t68-qa'; parent.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(dir=parent, prefix=kind+'-'))
    shell, data, home, tmp = (run/name for name in ('desktop-shell','data','home','temp'))
    for directory in (shell, data/'extensions', home/'AppData/Local', home/'AppData/Roaming', tmp, run/'frontend/dist'):
        directory.mkdir(parents=True, exist_ok=True)
    source = args.package/'resources/app/desktop-shell'
    shutil.copyfile(source.parent/'package.json', run/'package.json')
    for name in ('main.js','preload.js','engine.js','splash.html','icon.png'):
        shutil.copyfile(source/name, shell/name)
    shutil.copyfile(args.dist/'index.html', run/'frontend/dist/index.html')
    shutil.copytree(args.dist/'assets', run/'frontend/dist/assets')
    if kind == 'native': shutil.copyfile(args.jar, data/'extensions/base(6)-v1.6.76.jar')
    env = {k:v for k,v in os.environ.items() if not k.upper().startswith(('SHIORI_', 'ELECTRON_', 'DEBUG')) and k.upper() not in
           {'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','HTTP_PROXY','HTTPS_PROXY','ALL_PROXY'}}
    env.update(HOME=str(home), USERPROFILE=str(home), LOCALAPPDATA=str(home/'AppData/Local'), APPDATA=str(home/'AppData/Roaming'),
        XDG_CONFIG_HOME=str(home/'AppData/Roaming'), XDG_DATA_HOME=str(home/'AppData/Local'), XDG_CACHE_HOME=str(home/'cache'),
        TMP=str(tmp), TEMP=str(tmp), TMPDIR=str(tmp), NO_PROXY='127.0.0.1,localhost', SHIORI_ENGINE_HOST=kind,
        SHIORI_JAVA=str(args.package/'runtime/bin/java.exe'), SHIORI_ENGINE_DATA_DIR=str(data), SHIORI_ENGINE_LIB_DIR=str(args.package/'engine/lib'),
        SHIORI_HOST_DIST=str(args.package/'host'), SHIORI_CONTENT_WIDTH='1160', SHIORI_CONTENT_HEIGHT='780', SHIORI_SKIP_ENGINE_BUILD='1',
        JAVA_TOOL_OPTIONS=f'"-Duser.home={home}" "-Djava.io.tmpdir={tmp}" "-Dshiori.extensionsDir={data / "extensions"}" -XX:-UsePerfData')
    fixture = subprocess.Popen(['node','-e',FIX,str(ROOT/'desktop-shell/scripts/verify-komga-fixture.js')], env=env,
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8') if kind == 'native' else None
    cfg = {}; app = None
    try:
        if fixture:
            cfg = json.loads(fixture.stdout.readline()); assert urlsplit(cfg['address']).hostname == '127.0.0.1'
        app = subprocess.Popen([str(ROOT/'desktop-shell/node_modules/electron/dist/electron.exe'), str(run),
            '--remote-debugging-port=0','--remote-debugging-address=127.0.0.1','--disable-background-networking'],cwd=run,env=env,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
        ready = queue.Queue()
        def drain():
            for line in app.stdout:
                m = re.search(r'DevTools listening on (ws://127\.0\.0\.1:\d+/devtools/browser/[\w-]+)',line)
                if m: ready.put(m[1])
            ready.put(None)
        threading.Thread(target=drain,daemon=True).start()
        ws = ready.get(timeout=35); assert ws, 'own Electron exited before handshake'
        with sync_playwright() as pw:
            browser = pw.chromium.connect_over_cdp(ws); ctx = browser.contexts[0]
            p = ctx.pages[0] if ctx.pages else ctx.wait_for_event('page', timeout=30000)
            try:
                p.set_default_timeout(12000); p.wait_for_selector('[data-library-empty="shelf"]', timeout=45000)
                assert p.url.startswith((run/'frontend/dist').as_uri()+'/index.wired-')
                e = p.evaluate('async()=>{const {status,host,dataDir,baseUrl}=await window.shiori.engine.info();return {status,host,dataDir,baseUrl}}')
                assert e['status']=='ready' and e['host']==kind and Path(e['dataDir']).resolve()==data.resolve() and urlsplit(e['baseUrl']).hostname=='127.0.0.1'
                yield p, ctx.new_cdp_session(p), cfg
            finally:
                if not p.is_closed(): p.close()
    except Exception as exc:
        reason = str(exc)
        if cfg.get('key'): reason = reason.replace(cfg['key'], '<test-key>')
        raise RuntimeError(re.sub(r'([?&]token=)[^&\s]+',r'\1<hidden>',reason)) from None
    finally:
        if app:
            try: app.wait(timeout=12)
            except subprocess.TimeoutExpired:
                subprocess.run(['taskkill','/PID',str(app.pid),'/T','/F'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL); app.wait(timeout=8)
        if fixture:
            fixture.stdin.close(); cfg.update(json.loads(fixture.stdout.readline())); fixture.wait(timeout=8)


# Measure actual client rectangles and clipping ancestors, not just body.scrollWidth (often overflow:hidden).
METRICS = """() => {
 const q=s=>document.querySelector(s), r=e=>e?.getBoundingClientRect(), round=n=>Math.round(n||0),
 rect=e=>{const a=r(e);return a?[round(a.x), round(a.y), round(a.width), round(a.height)]:null},
 nav=q('nav[aria-label="主导航"],.rail'), sc=q('.scroll-body')||document.scrollingElement, reader=q('[data-reader-state]'),
 main=reader||q('main'), col=reader||q('[data-content-column]'), card=q('[data-manga-id]'),
 label=e=>e.getAttribute('data-action')||e.getAttribute('aria-label')||e.getAttribute('title')||e.textContent.trim().replace(/\\s+/g,' ').slice(0,28)||e.tagName,
 shape=r(nav), outside=[], strips=[], visibleActions=[];
 for(const e of (reader||q('.app')).querySelectorAll('button,a,input,select,[role="button"]')) {
   const a=r(e); if(a.width<2||a.height<2||a.bottom<=0||a.top>=innerHeight||getComputedStyle(e).visibility==='hidden')continue;
   let l=0,h=innerWidth,t=0,b=innerHeight,scrollable=false;
   for(let u=e.parentElement;u;u=u.parentElement){const s=getComputedStyle(u),z=r(u);
     if(['auto','scroll'].includes(s.overflowX)&&u.scrollWidth>u.clientWidth+1)scrollable=true;
     if(s.overflowX!=='visible'){l=Math.max(l,z.left+u.clientLeft);h=Math.min(h,z.left+u.clientLeft+u.clientWidth)}
     if(s.overflowY!=='visible'){t=Math.max(t,z.top+u.clientTop);b=Math.min(b,z.top+u.clientTop+u.clientHeight)}}
   if(a.bottom<=t||a.top>=b)continue;
   if(a.left<l-1||a.right>h+1) (scrollable?strips:outside).push(label(e)); else visibleActions.push(label(e));
 }
 const first=q('[data-library-empty="shelf"] .empty-title, .card-title, .row-title, [data-source-id], [data-detail-title]');
 const empty=q('[data-library-empty="shelf"]'), primary=[...(nav?.querySelectorAll('button:not(.rail-note)')||[])];
 const labelled=primary.filter(e=>{const span=e.querySelector('span'),a=r(span);return a&&a.width>4&&a.height>4&&getComputedStyle(span).visibility==='visible'});
 const navHit=primary.filter(e=>{const a=r(e);return a.width>1&&a.height>1&&e.contains(document.elementFromPoint(a.x+a.width/2,a.y+a.height/2))}).length;
 return {viewport:[innerWidth,innerHeight],nav:reader?null:rect(nav),navPosition:reader?'reader':!shape?'none':shape.width>shape.height?(shape.top>innerHeight/2?'bottom':'top'):'side',
  main:rect(main),column:rect(col),first:rect(first),card:rect(card),header:rect(q('.topbar')),rootOverflow:Math.max(0,document.documentElement.scrollWidth-innerWidth),
  paneOverflow:reader?0:Math.max(0,sc.scrollWidth-sc.clientWidth),clippedActions:[...new Set(outside)],
  navHits:navHit,navTextCount:labelled.length,scrollableStripItems:[...new Set(strips)],emptyActions:empty?Array.from(empty.querySelectorAll('button,a')).map(label):null,
  visibleMainNav:reader?null:[...(nav?.querySelectorAll('button')||[])].filter(e=>visibleActions.includes(label(e))).map(label),
  cardTitleVisible:card?(()=>{const a=r(card.querySelector('.card-title,.row-title,h3'));return a? a.top>=0&&a.bottom<=innerHeight :null})():null};
}"""


def resize(p, cdp, w):
    h = SIZES[w]
    cdp.send('Emulation.setDeviceMetricsOverride', {'width':w,'height':h,'screenWidth':w,'screenHeight':h,'deviceScaleFactor':1,'mobile':False})
    p.evaluate('()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r)))')
    assert p.evaluate('()=>[innerWidth,innerHeight]') == [w,h]


def nav(p,name):
    return p.get_by_role('navigation', name='主导航').get_by_role('button', name=name, exact=True)


def key_tab_to(p, target):
    for _ in range(80):
        if target.evaluate('e=>e===document.activeElement'): return True
        p.keyboard.press('Tab')
    return False


def native(args, w, sweep, report):
    result={'width':w}; report['interactions'].append(result)
    with window(args,'native') as (p, cdp, cfg):
        def sample(state):
            for width in (SIZES if args.phase=='baseline' and sweep else [w]):
                resize(p,cdp,width); m=p.evaluate(METRICS); report['layouts'][f'{width}/{state}']=m
                if (width,state) in {(390,'empty'),(1463,'library')}:
                    shot=cdp.send('Page.captureScreenshot',{'format':'png','fromSurface':True,'captureBeyondViewport':True,
                           'clip':{'x':0,'y':0,'width':width,'height':SIZES[width],'scale':1}})
                    raw=base64.b64decode(shot['data']); assert struct.unpack('>II',raw[16:24])==(width,SIZES[width]); (args.out/f'{width}-{state}.png').write_bytes(raw)
            resize(p,cdp,w)
            if sweep and args.phase=='baseline': print(state, [(x,report['layouts'][f'{x}/{state}']['column'],report['layouts'][f'{x}/{state}']['clippedActions']) for x in SIZES],flush=True)
        resize(p,cdp,w); sample('empty')
        candidate=args.phase=='candidate'
        go=p.locator('[data-action="discover-sources"]') if candidate else nav(p,'源目录')
        result['tabToBrowse']=key_tab_to(p,go); assert result['tabToBrowse'], 'Tab did not reach browse entry'
        if candidate and w in (390,1463): go.click()
        else: go.press('Enter')
        expect(p.locator('[data-source-count]')).to_have_attribute('data-source-count','4',timeout=30000); sample('sources')
        if candidate:
            p.locator('[data-action="manage-source-extensions"]').click(); p.locator('[data-extensions-page]').wait_for()
            result['directoryOpensExtensionManager']=True; nav(p,'源目录').click()
        p.locator(f'[data-source-id="{SID}"]').click(); p.locator('[data-browse-error]').wait_for(timeout=30000)
        p.locator('[data-action="configure-source"]').click(); form=p.locator(f'[data-preference-editor-source="{SID}"]')
        for key,val in [('Address',cfg['address']),('API key',cfg['key'])]:
            field=form.locator(f'[data-ext-pref-input="{key}"]'); field.wait_for(timeout=30000)
            if key=='API key': expect(field).to_have_attribute('type','password')
            field.fill(val)
            with p.expect_response(lambda r:r.request.method=='GET' and urlsplit(r.url).path=='/api/extensions/preferences' and SID in urlsplit(r.url).query) as read:
                with p.expect_response(lambda r:r.request.method=='PUT' and urlsplit(r.url).path=='/api/extensions/preferences') as resp:
                    form.locator(f'[data-ext-pref-save="{key}"]').click()
            assert resp.value.json()['ok']; screen=read.value.json(); assert screen['sourceId']==SID and screen['supported']
            def rows(items):
                for row in items:
                    yield row
                    yield from rows(row.get('children') or [])
            assert any(row['key']==key and row.get('value')==val for row in rows(screen['preferences'])), f'{key} did not persist'
            expect(field).to_have_value(val if key=='Address' else '',timeout=30000)
        assert cfg['key'] not in p.content(); p.locator('[data-action="retry-after-config"]').click()
        expect(p.locator('[data-browse-count]')).to_have_attribute('data-browse-count','1',timeout=30000); sample('popular')
        p.locator('[data-source-tab-button="search"]').click(); field=p.locator('[data-source-search-input]'); field.fill('Local Series'); field.press('Enter')
        expect(p.locator('[data-search-count]')).to_have_attribute('data-search-count','1'); sample('search')
        item=p.locator('[data-manga-id]').filter(has_text=cfg['title']); item_id=item.get_attribute('data-manga-id'); item.press('Enter')
        expect(p.locator('[data-detail-chapters]')).to_have_attribute('data-detail-chapters','1'); sample('detail')
        p.locator('[data-action="add-library"]').click(); expect(p.locator('[data-detail-in-library]')).to_have_attribute('data-detail-in-library','true')
        p.locator('[data-action="open-chapter"]').click(); reader=p.locator('[data-reader-state="ready"]'); reader.wait_for(); sample('reader')
        im=reader.locator('img.reader-page-image').first; result['decoded']=im.evaluate('async e=>{await e.decode();return [e.naturalWidth,e.naturalHeight]}'); assert result['decoded']==[1,1]
        if reader.get_attribute('data-reader-mode')!='single': p.locator('[data-reader-mode-button="single"]').click()
        expect(reader).to_have_attribute('data-reader-page-count','1'); expect(p.locator('[data-action="reader-next"]')).to_be_disabled()
        p.keyboard.press('ArrowRight'); expect(reader).to_have_attribute('data-reader-index','0'); p.keyboard.press('Escape')
        expect(p.locator('[data-detail-in-library]')).to_have_attribute('data-detail-in-library','true'); p.locator('[data-action="back-from-detail"]').click()
        expect(p.locator('[data-source-page]')).to_have_attribute('data-source-page',SID)
        if candidate:
            restored=p.locator('[data-source-page]'); expect(restored).to_have_attribute('data-source-tab','search')
            expect(p.locator('[data-source-search-input]')).to_have_value('Local Series')
            expect(restored).to_have_attribute('data-search-count','1',timeout=15000)
            expect(item).to_have_attribute('data-manga-id',item_id); result['exactSourceAndResultRestored']=True
        result['returnSearchTab']=p.locator('[data-source-page]').get_attribute('data-source-tab')
        result['returnSearchQuery']=p.locator('[data-source-page]').get_attribute('data-search-query')
        result['returnSearchResults']=p.locator('[data-source-page]').get_attribute('data-search-count')
        if candidate:
            item.click(); expect(p.locator('[data-detail-in-library]')).to_have_attribute('data-detail-in-library','true')
        nav(p,'书架').click(); expect(p.locator('[data-manga-id]').filter(has_text=cfg['title'])).to_have_count(1); sample('library')
        p.reload(); expect(p.locator('[data-manga-id]').filter(has_text=cfg['title'])).to_have_count(1,timeout=30000); result['shelfAfterRendererReload']=True
    assert cfg['bad']==0 and ['POST','/api/v1/series/list','key',200,1,'Local Series'] in cfg['traffic'], 'no matching authenticated source search'
    assert ['GET','/api/v1/books/local-book/pages/1','key',200,None,None] in cfg['traffic'], 'reader did not fetch the actual page'
    result['komgaPages']=1; result['passed']=True


def multipage(args):
    # Deliberately separate from Komga's one-page book. The built-in engine generates 24 real 640x960 PNGs.
    with window(args,'fixture') as (p,cdp,_):
        resize(p,cdp,576); p.locator('[data-action="discover-sources"]').click()
        p.locator('[data-source-id="1"]').click(); p.locator('[data-manga-id]').first.click()
        p.locator('[data-action="add-library"]').click(); expect(p.locator('[data-detail-in-library]')).to_have_attribute('data-detail-in-library','true')
        chapter=p.locator('[data-action="open-chapter"]').first; chapter.click(); reader=p.locator('[data-reader-state="ready"]')
        expect(reader).to_have_attribute('data-reader-page-count','24'); expect(reader).to_have_attribute('data-reader-index','0')
        if reader.get_attribute('data-reader-mode')!='single': p.locator('[data-reader-mode-button="single"]').click()
        def decoded():
            return reader.locator('img.reader-page-image').first.evaluate('async e=>{await e.decode(); return [e.naturalWidth,e.naturalHeight]}')
        p.keyboard.press('PageDown'); expect(reader).to_have_attribute('data-reader-index','1'); assert decoded()==[640,960]
        p.locator('[data-action="reader-next"]').click(); expect(reader).to_have_attribute('data-reader-index','2'); assert decoded()==[640,960]
        p.locator('[data-action="reader-exit"]').click(); chapter.wait_for()
        with p.expect_response(lambda r:r.request.method=='GET' and urlsplit(r.url).path=='/api/reader/pages') as wire: chapter.click()
        assert wire.value.json()['progress']['pageIndex']==2, 'saved position not read back by the engine'
        expect(reader).to_have_attribute('data-reader-index','2'); assert decoded()==[640,960]; p.keyboard.press('Escape')
        expect(p.locator('[data-detail-in-library]')).to_have_attribute('data-detail-in-library','true')
        return {'host':'built-in fixture (not Komga)', 'viewport':[576,1024], 'pageCount':24,'indexSequence':[0,1,2],
                'nextActions':['PageDown','click'],'decoded':[640,960],'restoredIndex':2,'detailStillInLibrary':True}


def layout_failures(layouts):
    issues=[]
    for label,m in layouts.items():
        width,state=label.split('/'); w=int(width); h=SIZES[w]
        if max(m['rootOverflow'],m['paneOverflow'])>1 or m['clippedActions']:
            issues.append(f"{label}: horizontal overflow {m['rootOverflow']}/{m['paneOverflow']}, clipped actions={m['clippedActions']}")
        if state=='reader':
            x,y,ww,hh=m['main']
            if max(abs(x),abs(y),abs(ww-w),abs(hh-h))>2 or m['navHits']:
                issues.append(f"{label}: reader not exclusive, bounds={m['main']}, nav hits={m['navHits']}")
        elif m['navHits']<5 or (w<=680 and m['navPosition']!='bottom') or (w>=1201 and (m['navPosition']!='side' or m['navTextCount']<5)):
            issues.append(f"{label}: navigation={m['navPosition']}, reachable={m['navHits']}, labels={m['navTextCount']}")
    return issues


def main():
    arg=argparse.ArgumentParser(description=__doc__)
    arg.add_argument('--phase', choices=['baseline','candidate'], required=True); arg.add_argument('--package',type=Path,required=True)
    arg.add_argument('--jar',type=Path,required=True); arg.add_argument('--dist',type=Path); arg.add_argument('--out',type=Path,required=True)
    args=arg.parse_args(); args.package=args.package.resolve(); args.dist=(args.dist or args.package/'frontend/dist').resolve()
    assert hashlib.sha256(args.jar.read_bytes()).hexdigest()==PIN
    args.out.mkdir(parents=True,exist_ok=True)
    if any(args.out.iterdir()): raise SystemExit('--out must be empty; existing evidence is not overwritten')
    report={'phase':args.phase,'method':'Real Windows Electron/Chromium CDP CSS viewport; not Android on-device. Fresh engine, plugin and profile per interaction run.',
            'assets':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted((args.dist/'assets').glob('*')) if p.suffix in {'.js','.css'}},'layouts':{},'interactions':[]}
    widths=list(SIZES) if args.phase=='candidate' else [1920]
    failed=[]
    for i,width in enumerate(widths):
        try: native(args,width,i==0,report)
        except Exception as exc:
            msg=str(exc) or type(exc).__name__; failed.append((width,msg)); print('FAIL',width,msg,flush=True)
        (args.out/'measurements.json').write_text(json.dumps(report,ensure_ascii=False,indent=1)+'\n',encoding='utf-8')
    if args.phase=='candidate':
        try: report['multipageFixture']=multipage(args)
        except Exception as exc: failed.append(('24-page fixture',str(exc) or type(exc).__name__))
        failed.extend(('layout',issue) for issue in layout_failures(report['layouts']))
    report['failures']=failed
    (args.out/'measurements.json').write_text(json.dumps(report,ensure_ascii=False,indent=1)+'\n',encoding='utf-8')
    if failed:
        for step,reason in failed: print('FAILED:',step,reason,flush=True)
        raise SystemExit(1)
    print('Finished interaction widths:',widths,'; layout viewports:',list(SIZES))


if __name__=='__main__': main()
