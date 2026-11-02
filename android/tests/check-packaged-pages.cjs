// Exercise Android's lazy library and its sibling review files over a local origin.
const fs=require('fs'),path=require('path'),http=require('http'),assert=require('assert');
const {chromium}=require('../node_modules/playwright');
const root=path.resolve(process.argv[2]);
const server=http.createServer((req,res)=>{
  const file=path.resolve(root,'.'+decodeURIComponent(new URL(req.url,'http://localhost').pathname));
  if(!file.startsWith(root+path.sep)||!fs.existsSync(file)||!fs.statSync(file).isFile()){
    res.writeHead(404);res.end();return;
  }
  res.setHeader('Content-Type',file.endsWith('.html')?'text/html; charset=utf-8':'application/octet-stream');
  fs.createReadStream(file).pipe(res);
});
(async()=>{
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const browser=await chromium.launch({headless:true});
  try{
    const page=await browser.newPage({viewport:{width:390,height:844}}),errors=[];
    await page.addInitScript(()=>{
      window.ChessApp={
        loadNote:key=>localStorage.getItem('native-test:'+key)||'',
        saveNote:(key,value)=>{localStorage.setItem('native-test:'+key,value);return true;}
      };
    });
    page.on('pageerror',e=>errors.push(e.message));
    await page.goto(`http://127.0.0.1:${server.address().port}/index.html`);
    const games=await page.evaluate(()=>library.games.map(({html,...game})=>game));
    assert.equal(games.length,2);
    for(const game of games){
      await page.locator('.game').evaluateAll((buttons,id)=>buttons.find(b=>b.dataset.game===id).click(),game.id);
      const frame=page.frameLocator('#review-frame');
      await frame.locator('#board .square').last().waitFor();
      await page.waitForFunction(id=>{
        try{return document.getElementById('review-frame').contentWindow.eval('DATA.meta.stem')===id}catch{return false}
      },game.id);
      assert.equal(await frame.locator('.square').count(),64);
      assert(await frame.locator('#board img').evaluateAll(images=>images.every(i=>i.complete&&i.naturalWidth>0)));
      await frame.locator('#notes').fill('RC note recovery fixture');
      assert.equal(await frame.locator('body').evaluate(()=>localStorage.getItem('native-test:'+DATA.meta.noteKey)), 'RC note recovery fixture');
      await frame.locator('body').evaluate(()=>{
        localStorage.removeItem(DATA.meta.noteKey);
        document.getElementById('notes').value='';
        location.reload();
      });
      await page.waitForFunction(()=>{
        try{return document.getElementById('review-frame').contentWindow.document.getElementById('notes').value==='RC note recovery fixture'}catch{return false}
      });
      const lessons=await frame.locator('body').evaluate(()=>DATA.lessons.map(l=>l.bestUci));
      for(let i=0;i<lessons.length;i++){
        await frame.locator('#lesson-list button').nth(i).click();
        await frame.locator('#try').click();
        await frame.locator(`[data-square="${lessons[i].slice(0,2)}"]`).click();
        await frame.locator(`[data-square="${lessons[i].slice(2,4)}"]`).click();
        assert((await frame.locator('#feedback').innerText()).includes('找到了'));
      }
      await frame.locator('#tab-replay').click();
      await frame.locator('#last').click();
      assert.equal(await frame.locator('#movelist button').count(),game.plies);
      assert((await frame.locator('#state-label').innerText()).includes(game.result));
      const first=await frame.locator('.square').first().getAttribute('data-square');
      await frame.locator('#flip').click();
      assert.notEqual(await frame.locator('.square').first().getAttribute('data-square'),first);
      for(const width of [390,320]){
        await page.setViewportSize({width,height:844});
        assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
        assert(await frame.locator('body').evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
      }
    }
    await page.locator('#side').selectOption('white');
    assert.equal(await page.locator('.game').count(),1);
    await page.locator('#side').selectOption('black');
    assert.equal(await page.locator('.game').count(),1);
    assert.deepEqual(errors,[]);
    await page.screenshot({path:path.join(root,'mobile-verified.png'),fullPage:false});
    console.log(JSON.stringify({passed:true,games:games.length,lazyLibrary:true,practice:true,replay:true,nativeNoteRecovery:true,widths:[390,320]}));
  }finally{await browser.close();server.close();}
})().catch(e=>{console.error(e);server.close();process.exitCode=1});
