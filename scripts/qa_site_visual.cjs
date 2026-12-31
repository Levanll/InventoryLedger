'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { execFileSync } = require('node:child_process');
const { chromium } = require(path.join(process.env.QA_NODE_ROOT, 'node_modules/playwright-core'));

const profiles = {
  'Levanll/StoveSide': {
    root: 'docs', version: '1.0.7', nav: '.site-header .nav a,.site-header .lang',
    cards: '.card,.model-item,.shot,.swatch,.download,.hero-preview', links: '.hero-actions .btn-primary',
    linkUrls: ['https://github.com/Levanll/StoveSide/releases/latest','https://github.com/Levanll/StoveSide/releases/latest'],
    versionSelector: '.hero-meta', navCount: 5, skip: '#top', imageCount: 4,
    cssShas: {'docs/index.html':'eb9dd497f906a6c982cd6bc103e1654425986f36','docs/en/index.html':'c8429f987031ca80fda8194bb5845ac5c4e84c0b','docs/style.css':'ae22338b828134d1cc867365a25c596e7df6eb9a'},
  },
  'Levanll/InventoryLedger': {
    root: 'docs', version: 'v1.4.5', nav: '.site-header .site-nav a',
    cards: '.card,.gallery,.grid-2,.spec-table,.hero-img,.checksum', links: '.hero-actions .btn-primary,#install .btn-primary',
    linkUrls: ['https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk','https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.5'],
    versionSelector: '.hero-badge', navCount: 5, skip: '#main', imageCount: 10, gallery: true,
    cssShas: {'docs/index.html':'80c451313626e07e1a807804a894d240eafb134f','docs/en/index.html':'13226bcd1ddbd2249164452be0ed3e04052c8084','docs/style.css':'4168fb50c1a742fce11958188d6d10b3cef10c22'},
  },
  'Levanll/LanPulse': {
    root: 'site', version: 'v1.7.94', nav: '.site-header .site-nav a',
    cards: '.card,.note-box,.region-table,.shots figure:not([aria-hidden="true"])',
    links: '.hero .cta-row .btn',
    linkUrls: ['https://github.com/Levanll/LanPulse/releases/download/v1.7.94/LanPulse-1.7.94-Setup.exe','https://github.com/Levanll/LanPulse/releases/download/v1.7.94/LanPulse-1.7.94-win64-portable.zip'],
    versionSelector: '.hero-note', navCount: 5, imageCount: 6, lan: true,
    cssShas: {'site/style.css':'ec3eb5135c4a6b707c60fc15050c1a6d6de3ac27','site/index.html':'006fd78034bc83bdbb7b2142fff23c11b5f23db6','site/en/index.html':'24b4813d052f42c89ff1b229efacdb399d8cf8e0'},
  },
};
const cfg = profiles[process.env.GITHUB_REPOSITORY];
assert(cfg, 'unknown repository');
if(cfg.gallery) assert.equal(process.env.GITHUB_REF,'refs/heads/qa/site-visual-inventory-20261231-v4');
assert.match(process.env.GITHUB_REF || '', /^refs\/heads\/qa\/site-visual-[a-zA-Z0-9._-]+$/);
const git = (...a) => execFileSync('git', a, {encoding:'utf8'}).trim();
assert.equal(git('rev-parse','HEAD'), process.env.GITHUB_SHA);
for (const [name, sha] of Object.entries(cfg.cssShas)) assert.equal(git('hash-object',name),sha, name);
console.log('EXACT_CHECKOUT',git('rev-parse','HEAD'),git('rev-parse','HEAD^{tree}'));

const root = fs.realpathSync(cfg.root);
const mime = {'.html':'text/html; charset=utf-8','.css':'text/css; charset=utf-8','.js':'text/javascript; charset=utf-8','.json':'application/json','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg','.svg':'image/svg+xml','.ico':'image/x-icon','.webp':'image/webp'};
const server = http.createServer((req,res) => {
  try {
    assert.equal(req.method,'GET');
    const pathname = decodeURIComponent(new URL(req.url,'http://127.0.0.1').pathname);
    let p = path.resolve(root,'.'+pathname);
    assert(p===root || p.startsWith(root+path.sep));
    if (fs.statSync(p).isDirectory()) p=path.join(p,'index.html');
    p=fs.realpathSync(p);
    assert(p.startsWith(root+path.sep));
    const type=mime[path.extname(p)]; assert(type);
    const data=fs.readFileSync(p);
    res.writeHead(200,{'Content-Type':type,'Content-Length':data.length,'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'});
    res.end(data);
  } catch {
    res.writeHead(404); res.end();
  }
});
async function main() {
  await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(0,'127.0.0.1',resolve);});
  const origin='http://127.0.0.1:'+server.address().port;
  let browser, count=0;
  try {
    browser=await chromium.launch({headless:true,channel:'chrome'});
    console.log('CHROMIUM_VERSION',browser.version());
    for (const [language, route] of [['zh','/'],['en','/en/index.html']]) {
      for (const width of [360,768,1366]) {
        for (const colorScheme of ['light','dark']) {
          const label=[language,width,colorScheme].join(' ');
          const context=await browser.newContext({viewport:{width,height:900},colorScheme,reducedMotion:'reduce',serviceWorkers:'block'});
          try {
            const failed=[], errors=[], outside=[];
            await context.route('**/*', async (r)=>{
              if (r.request().url().startsWith(origin+'/')) await r.continue();
              else {outside.push(new URL(r.request().url()).protocol);await r.abort();}
            });
            const page=await context.newPage();page.setDefaultTimeout(10000);
            page.on('pageerror',e=>errors.push(e.name));
            page.on('response',r=>{if(r.status()>=400&&!r.url().endsWith('/favicon.ico'))failed.push(r.status());});
            assert.equal((await page.goto(origin+route,{waitUntil:'load'})).status(),200,label);
            assert.equal(await page.locator('html').getAttribute('lang'),language==='zh'?'zh-CN':'en');
            assert((await page.locator(cfg.versionSelector).first().innerText()).includes(cfg.version),label+' version');
            if(cfg.gallery) {
              assert.equal((await page.locator('.hero-badge').innerText()).trim(),'v1.4.5 · Android 7.0+ · 3.07 MB',label+' public release badge');
              const cells=(await page.locator('#install .spec-table td').allTextContents()).map(v=>v.trim());
              assert.deepEqual(cells.slice(0,2),['1.4.5 (versionCode 11)','3,074,443 B (3.07 MB)'],label+' exact public version and size');
              assert.equal((await page.locator('.checksum code').innerText()).trim(),'179d7476319f0bf44c947a696c70065dbf60b58698725bae022821303709c38f',label+' public release checksum');
              assert.equal((await page.locator('.hero-actions .btn-primary .btn-sub').innerText()).trim(),'InventoryLedger-1.4.5.apk',label+' public filename');
              assert((await page.locator('#install pre code').innerText()).includes('adb install -r InventoryLedger-1.4.5.apk'),label+' exact upgrade command');
            }
            assert.deepEqual(await page.locator(cfg.links).evaluateAll(ls=>ls.map(e=>e.href)),cfg.linkUrls,label+' CTA href');
            assert.equal(await page.locator(cfg.nav).count(),cfg.navCount,label+' nav count');
            // Count intended source images before lazy loading; visibility is
            // tested only after each image is reached via real scrolling.
            const imageSelector=cfg.lan?'.shots figure:not([aria-hidden="true"]) img':'img';
            const intendedImages=page.locator(imageSelector);
            assert.equal(await intendedImages.count(),cfg.imageCount,label+' intended DOM images');
            for (const img of await intendedImages.all()) {
              await img.evaluate(e=>{const target=e.closest('figure')||e;target.scrollIntoView({block:'center',inline:'center',behavior:'instant'});});
              await img.evaluate(e=>e.scrollIntoView({block:'center',inline:'center',behavior:'instant'}));
              await img.evaluate(async e=>{
                let timer;
                try{await Promise.race([e.decode(),new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('reachable image decode timeout')),8000);})]);}
                finally{clearTimeout(timer);}
              });
              await img.scrollIntoViewIfNeeded();
              assert(await img.isVisible(),label+' image visible after scroll/decode');
              const dim=await img.evaluate(e=>{
                const s=getComputedStyle(e), r=e.getBoundingClientRect();
                let left=0,top=0,right=innerWidth,bottom=innerHeight;
                for(let a=e.parentElement;a;a=a.parentElement){
                  const as=getComputedStyle(a), ar=a.getBoundingClientRect();
                  if(/^(hidden|auto|scroll|clip)$/.test(as.overflowX)){
                    left=Math.max(left,ar.left+a.clientLeft);
                    right=Math.min(right,ar.left+a.clientLeft+a.clientWidth);
                  }
                  if(/^(hidden|auto|scroll|clip)$/.test(as.overflowY)){
                    top=Math.max(top,ar.top+a.clientTop);
                    bottom=Math.min(bottom,ar.top+a.clientTop+a.clientHeight);
                  }
                }
                return {nw:e.naturalWidth,nh:e.naturalHeight,
                  w:e.clientWidth-parseFloat(s.paddingLeft)-parseFloat(s.paddingRight),
                  h:e.clientHeight-parseFloat(s.paddingTop)-parseFloat(s.paddingBottom),fit:s.objectFit,
                  rw:r.width,rh:r.height,visibleW:Math.max(0,Math.min(r.right,right)-Math.max(r.left,left)),
                  visibleH:Math.max(0,Math.min(r.bottom,bottom)-Math.max(r.top,top)),
                  viewportW:innerWidth,viewportH:innerHeight,
                  declaredW:e.getAttribute('width'),declaredH:e.getAttribute('height'),src:e.currentSrc};
              });
              assert(dim.nw>0&&dim.nh>0&&dim.w>0&&dim.h>0,label+' image loaded');
              assert(dim.fit==='contain'||Math.abs(dim.h-dim.w*dim.nh/dim.nw)<4,label+' image aspect');
              assert(dim.visibleW>=Math.min(dim.rw,dim.viewportW)-2,label+' image horizontally reachable without clipping');
              assert(dim.visibleH>=Math.min(dim.rh,dim.viewportH)*0.5,label+' image vertically reachable');
              assert((await img.getAttribute('alt')||'').length>0,label+' image alt');
              if(cfg.gallery){
                const sizes={
                  'hero-banner-zh.png':[1280,420],'hero-banner-en.png':[1280,420],
                  'list.png':[1260,2590],'usedup.png':[1260,2590],
                  'list-groups.png':[1256,2563],'expired.png':[1256,2563],
                  'picker.png':[1256,2563],'expiry.png':[1256,2563],
                  'stats.png':[1256,2563],'inbound.png':[1256,2563],'category.png':[1256,2563],
                };
                const expected=sizes[new URL(dim.src).pathname.split('/').pop()];
                assert(expected,label+' known source image');
                assert.deepEqual([dim.nw,dim.nh],expected,label+' exact Inventory intrinsic size');
                assert.deepEqual([dim.declaredW,dim.declaredH],expected.map(String),label+' matching reserved size');
              }
              if(!cfg.gallery&&!cfg.lan){
                assert.equal(dim.nw,1080,label+' Stove intrinsic width');
                assert.equal(dim.nh,2340,label+' Stove intrinsic height');
                assert.equal(dim.declaredW,'1080',label+' Stove reserved width');
                assert.equal(dim.declaredH,'2340',label+' Stove reserved height');
              }
            }
            const geom=await page.evaluate(({nav,cards,links})=>{
              const w=document.documentElement.clientWidth;
              const sel=[nav,cards,links].join(',');
              return {w,scroll:document.documentElement.scrollWidth,body:document.body.scrollWidth,
                clipped:[...document.querySelectorAll(sel)].flatMap(e=>{
                  const r=e.getBoundingClientRect(),s=getComputedStyle(e);
                  return r.width<=0||r.height<=0||r.left< -1||r.right>w+1||s.display==='none'||s.visibility==='hidden'||(!e.matches('.gallery,.region-table')&&e.scrollWidth>e.clientWidth+2)?[e.className||e.tagName]:[];
                }),
                nav:[...document.querySelectorAll(nav)].map(e=>({h:e.getBoundingClientRect().height,w:e.getBoundingClientRect().width})),
                focusedBg:getComputedStyle(document.body).backgroundColor,
                scheme:matchMedia('(prefers-color-scheme: dark)').matches
              };
            },cfg);
            assert.equal(geom.w,width,label+' viewport');
            assert.equal(geom.scroll,width,label+' root overflow');
            assert.equal(geom.body,width,label+' body overflow');
            assert.deepEqual(geom.clipped,[],label+' clipped control/card');
            assert.equal(geom.scheme,colorScheme==='dark',label+' color scheme');
            assert.equal(geom.focusedBg,cfg.lan?'rgb(11, 15, 20)':cfg.gallery?'rgb(10, 14, 22)':colorScheme==='dark'?'rgb(33, 26, 22)':'rgb(253, 248, 243)',label+' actual background');
            assert(geom.nav.every(e=>e.w>0&&e.h>= (cfg.lan?(width<=720?40:18):cfg.gallery?(width<=720?36:18):44)),label+' nav hit region');
            if(cfg.gallery) {
              const gallery=page.locator('.gallery');
              assert.equal(await gallery.getAttribute('tabindex'),'0');
              assert.equal(await gallery.locator('.shot').count(),9);
              assert(await gallery.evaluate(e=>e.scrollWidth>e.clientWidth),label+' scrollable gallery');
              await gallery.evaluate(e=>{e.scrollLeft=0;}); await gallery.focus(); await page.keyboard.press('ArrowRight');
              await page.waitForFunction(()=>document.querySelector('.gallery').scrollLeft>0);
            }
            if(cfg.lan) {
              assert.equal(await page.locator('.hero-img:visible').count(),0,label+' legacy banner hidden');
              assert.equal(await page.locator('.shots figure[aria-hidden="true"]:visible').count(),0,label+' duplicate gallery');
              assert.equal(await page.locator('.shots-track').evaluate(e=>getComputedStyle(e).animationName),'none');
            }
            await page.goto(origin+route+'?keyboard=1',{waitUntil:'load'});
            if(cfg.skip) {
              await page.keyboard.press('Tab');
              assert.equal(await page.evaluate(()=>document.activeElement.className),'skip-link',label+' skip first');
              assert(await page.locator('.skip-link').evaluate(e=>e.getBoundingClientRect().top>=0 && getComputedStyle(e).outlineStyle!=='none'),label+' skip visible');
              await page.keyboard.press('Enter');
              assert.equal(await page.evaluate(()=>location.hash),cfg.skip,label+' skip destination');
              assert.equal(await page.evaluate(()=>document.activeElement.id),cfg.skip.slice(1),label+' skip focus');
              await page.goto(origin+route+'?keyboard=2',{waitUntil:'load'});
            }
            const seen=[];
            for(let i=0;i<cfg.navCount+3;i++) {
              await page.keyboard.press('Tab');
              const v=await page.evaluate((nav)=>{
                const e=document.activeElement,s=getComputedStyle(e);
                return {isNav:e.matches(nav),href:e.getAttribute('href'),focus:s.outlineStyle!=='none'&&parseFloat(s.outlineWidth)>0};
              },cfg.nav);
              if(v.isNav){assert(v.focus,label+' nav outline');seen.push(v.href);}
              if(seen.length===cfg.navCount)break;
            }
            assert.equal(new Set(seen).size,cfg.navCount,label+' keyboard nav reachability');
            const anchors=await page.locator(cfg.nav).evaluateAll(es=>es.map(e=>e.getAttribute('href')).filter(h=>h.startsWith('#')));
            for(const h of anchors){
              assert.equal(await page.locator(h).count(),1,label+' anchor exists');
            }
            if(anchors.length){
              await page.locator('.site-header a[href="'+anchors[0]+'"]').click();
              assert.equal(await page.evaluate(()=>location.hash),anchors[0]);
              const top=await page.locator(anchors[0]).evaluate(e=>e.getBoundingClientRect().top);
              const bottom=await page.locator('.site-header').evaluate(e=>e.getBoundingClientRect().bottom);
              assert(top>=Math.max(0,bottom)-2,label+' section not hidden by header');
            }
            assert.deepEqual(errors,[],label+' page errors');
            assert.deepEqual(failed,[],label+' resource failures');
            assert.deepEqual(outside,[],label+' external resource attempts');
            count++;console.log('VISUAL_PASS',label,'images',cfg.imageCount,'background',geom.focusedBg,'nav',cfg.navCount);
          } finally {await context.close();}
        }
      }
    }
    assert.equal(count,12);console.log('VISUAL_QA_PASS_12_CASES');
  } finally {if(browser)await browser.close();await new Promise(resolve=>server.close(resolve));}
}
main().catch(e=>{console.error(e);process.exitCode=1;});
