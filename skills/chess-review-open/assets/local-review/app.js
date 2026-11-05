/* SPDX-License-Identifier: GPL-3.0 */
'use strict';
const $ = id => document.getElementById(id);
let token='', pieces={}, report=null, event=null, line=null, cursor=0, flipped=false;
let playing=null, jobId=null, practice=false, selected=null, hintIndex=0, answerEvidence=null, busy=false;
let attempts={tries:0,hints:0,solved:0,revealed:false}, answerGeneration=0;
const branchNames={actual:'实战发生',counterfactual:'对手本可如此',alternative:'推荐方案',answer:'你的走法 · 对手应对',defense:'防守证书 · 代表变化'};
let auditJob=null, corpus=null, corpusCase=null, corpusCursor=0;
const playerName=(value,fallback)=>!value||value==='?'?fallback:value;
const pieceNames={k:'王',q:'后',r:'车',b:'象',n:'马',p:'兵'};
const SAMPLE='[Event "教学样例：学者将杀"]\n[White "白方示范"]\n[Black "黑方示范"]\n[Result "1-0"]\n\n1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0';
function message(text){$('message').textContent=text;}
async function api(path,body){
 const response=await fetch(path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json','X-Review-Token':token},body:JSON.stringify(body)});
 const data=await response.json();if(!response.ok)throw Error(data.error||'操作未完成');return data;
}
function button(text,handler,cls=''){const b=document.createElement('button');b.type='button';b.textContent=text;b.className=cls;b.onclick=handler;return b;}
function stop(){clearInterval(playing);playing=null;$('play').textContent='自动播放';}
function resetExercise(){practice=false;selected=null;answerGeneration++;$('answerForm').hidden=true;$('practice').hidden=false;$('hintText').textContent='';$('answerFeedback').textContent='';$('answerLine').hidden=true;$('attempts').textContent='';hintIndex=0;answerEvidence=null;attempts={tries:0,hints:0,solved:0,revealed:false};}
function cells(fen){const map={};fen.split(' ')[0].split('/').forEach((row,r)=>{let f=0;for(const ch of row){if(/[1-8]/.test(ch))f+=Number(ch);else map[String.fromCharCode(97+f++)+(8-r)]=ch;}});return map;}
function activeStates(){return line?line.states:report.states;}
function renderBoard(){
 if(!report)return;const states=activeStates(),state=states[cursor],map=cells(state.fen);$('board').replaceChildren();
 const files=flipped?'hgfedcba':'abcdefgh',ranks=flipped?'12345678':'87654321';
 for(const rank of ranks)for(const file of files){const sq=file+rank,piece=map[sq],b=button('',()=>chooseSquare(sq,map));const isDark=(file.charCodeAt(0)-97+Number(rank))%2===0;
 b.className='square'+(isDark?' dark':'')+(selected===sq?' selected':'')+([state.from,state.to].includes(sq)?' last':'');
 b.setAttribute('aria-label',sq+(piece?'，'+(piece===piece.toUpperCase()?'白':'黑')+pieceNames[piece.toLowerCase()]:'，空格'));
 if(piece){const icon=document.createElement('span');icon.innerHTML=pieces[piece];icon.style.display='contents';b.append(icon);}
 if(file===files[0]||rank===ranks[7]){const coord=document.createElement('span');coord.className='coord';coord.textContent=file===files[0]&&rank===ranks[7]?sq:file===files[0]?rank:file;b.append(coord);}
 $('board').append(b);}
 $('step').textContent=practice?'等待你的走法':`${cursor} / ${states.length-1}`;$('prev').disabled=practice||cursor===0;$('next').disabled=practice||cursor===states.length-1;$('play').disabled=practice;$('reset').disabled=practice;
 $('boardLabel').textContent=practice?'练习 · 你会怎么走？':line?branchNames[line.kind]:'完整棋谱 · 实战';
 $('moveCaption').textContent=(state.san?'当前着法：'+state.san+'。 ':'')+state.turn+'走棋'+(state.mate?' · 已将死':state.check?' · 正被将军':'');
 document.querySelectorAll('#moves button').forEach((b,i)=>b.classList.toggle('active',!line&&i+1===cursor));
 if(!event)renderDefense();
}
function chooseSquare(sq,map){
 if(!practice||busy)return;const piece=map[sq],side=event.side==='white';
 if(!selected&&(!piece||(piece===piece.toUpperCase())!==side))return;
 if(!selected||piece&&(piece===piece.toUpperCase())===side){selected=sq;renderBoard();return;}
 let uci=selected+sq;const moving=map[selected];if(moving&&moving.toLowerCase()==='p'&&/[18]$/.test(sq))uci+=$('promotion').value;
 $('answer').value=uci;selected=null;renderBoard();$('submitAnswer').focus();
}
function setLine(value){stop();line=value;cursor=0;selected=null;renderBoard();if(value){$('outcome').textContent=value.outcome;$('scope').textContent=value.limitation;}else{$('outcome').textContent='';$('scope').textContent='';}}
function chooseEvent(e){
 event=e;resetExercise();$('exercisePanel').hidden=!e.exercise;$('eventTitle').textContent=e.title;
 $('eventLabel').textContent=e.label+' · '+(e.stable?'两轮分析较稳定':'分析仍有变化');
 $('explanationText').textContent=e.explanation;$('habit').textContent=e.habit;$('lesson').hidden=false;
 $('branches').replaceChildren();for(const evidence of e.evidence)$('branches').append(button(branchNames[evidence.kind],()=>{resetExercise();showExplanation();setLine(evidence);}));
 $('technicalText').textContent=JSON.stringify({覆盖:e.coverage,证据:e.evidenceLevel,期望得分损失:e.loss,候选走法:e.candidates,引擎:report.engine,版本:report.version},null,2);
 document.querySelectorAll('.moment').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.event===e.id)));
 setLine(e.evidence[1]);showExplanation();
 renderDefense();renderMaterial();
}
function showExplanation(){for(const id of ['explanationText','branches','outcome','scope','lesson','verificationPanel'])$(id).hidden=practice;$('materialDetails').hidden=practice||!event||!(event.sacrifice||event.recommendedSacrifice);$('technical').hidden=practice||$('deep').getAttribute('aria-pressed')!=='true';}
function showReport(value){
 stop();resetExercise();report=value;event=null;flipped=value.side==='black';line=null;cursor=0;
 $('importPanel').hidden=true;$('progressPanel').hidden=true;$('reportPanel').hidden=false;message('');
 $('corpusPanel').hidden=true;
 $('reportTitle').textContent=playerName(value.headers.White,'白方')+' 对 '+playerName(value.headers.Black,'黑方');
 $('reportMeta').textContent=`棋谱结果 ${value.headers.Result||'*'} · ${value.moves.length} 个半回合 · ${value.status==='complete'?'分析完成':'部分分析'} · 本地保存`;
 $('summary').textContent=value.summary;$('moments').replaceChildren();
 for(const e of value.events){const b=button(e.title,()=>chooseEvent(e),'moment');b.dataset.event=e.id;const sub=document.createElement('span');sub.textContent=e.label+' · '+(e.exercise?'可练习':'比较变化');b.append(sub);$('moments').append(b);}
 $('moves').replaceChildren();value.states.slice(1).forEach((state,i)=>{$('moves').append(button(`${value.states[i].number}${value.states[i].color==='white'?'.':'…'} ${state.san}`,()=>{resetExercise();showExplanation();setLine(null);cursor=i+1;renderBoard();}));});
 if(value.events.length)chooseEvent(value.events[0]);else{
 $('eventLabel').textContent='完整棋谱';$('eventTitle').textContent='按自己的节奏回看';$('explanationText').textContent='当前预算内没有可靠的重点卡片。完整棋谱保留了每一步，可以逐步回放。';
 $('branches').replaceChildren();$('outcome').textContent='';$('scope').textContent='';$('lesson').hidden=true;$('exercisePanel').hidden=true;$('technical').hidden=true;$('materialDetails').hidden=true;$('verificationPanel').hidden=false;renderBoard();renderDefense();}
 history.replaceState(null,'','#'+value.revision);
}
async function loadHistory(){
 const records=await api('/api/reports');$('history').replaceChildren();
 if(!records.length){$('history').textContent='完成第一盘分析后，报告会保存在这里。';return;}
 for(const r of records){const b=button(`${playerName(r.headers.White,'白方')} 对 ${playerName(r.headers.Black,'黑方')}`,async()=>{try{showReport(await api('/api/reports/'+r.revision));}catch(e){message(e.message);}},'history-row');const sub=document.createElement('small');sub.textContent=new Date(r.createdAt).toLocaleString()+' · '+(r.status==='complete'?'完整':'部分');b.append(sub);$('history').append(b);}
}
$('sample').onclick=()=>{$('pgn').value=SAMPLE;$('side').value='black';$('gameLabel').hidden=true;message('已载入教学样例，演示黑方漏看将杀。点击“分析这盘棋”开始实际计算。');};
$('sacrificeSample').onclick=()=>{$('pgn').value='[Event "歌剧院之局：弃后将杀"]\n[White "Morphy"]\n[Black "Duke / Count"]\n[SetUp "1"]\n[FEN "4kb1r/p2n1ppp/4q3/4p1B1/4P3/1Q6/PPP2PPP/2KR4 w k - 0 16"]\n[Result "1-0"]\n\n16. Qb8+ Nxb8 17. Rd8# 1-0';$('side').value='white';$('gameLabel').hidden=true;message('已载入歌剧院之局的最后三步，点击分析以查看弃后账本与将杀证明。');};
$('file').onchange=async()=>{const f=$('file').files[0];if(!f)return;if(f.size>256*1024){message('文件超过 256 KB，请拆分棋谱。');return;}$('pgn').value=await f.text();$('gameLabel').hidden=true;};
$('pgn').oninput=()=>{$('gameLabel').hidden=true;};
$('importForm').onsubmit=async ev=>{
 ev.preventDefault();$('start').disabled=true;message('');
 try{const pgn=$('pgn').value;const imported=await api('/api/import',{pgn});
 if(imported.games.length>1&&$('gameLabel').hidden){$('game').replaceChildren();for(const g of imported.games){const option=document.createElement('option');option.value=g.index;option.textContent=`${g.index+1}. ${g.headers.White} 对 ${g.headers.Black}`;$('game').append(option);}$('gameLabel').hidden=false;message('文件包含多盘棋，请选择对局，再点击分析。');return;}
 const result=await api('/api/review',{pgn,index:$('gameLabel').hidden?0:Number($('game').value),side:$('side').value});jobId=result.jobId;
 $('importPanel').hidden=true;$('reportPanel').hidden=true;$('progressPanel').hidden=false;$('cancel').disabled=false;
 while(jobId){const job=await api('/api/jobs/'+jobId);$('phase').textContent=job.phase;$('progressText').textContent=`当前阶段 ${job.done} / ${job.total}。关键局面将使用更多计算，取消可保留已完成部分。`;$('progress').max=Math.max(1,job.total);$('progress').value=job.done;
 if(job.status==='error')throw Error(job.error);if(job.status==='complete'){jobId=null;showReport(await api('/api/reports/'+job.revision));break;}await new Promise(r=>setTimeout(r,500));}
 }catch(e){message(e.message);$('progressPanel').hidden=true;$('importPanel').hidden=false;}finally{$('start').disabled=false;}
};
$('cancel').onclick=async()=>{try{await api('/api/cancel',{jobId});$('cancel').disabled=true;$('phase').textContent='正在停止当前搜索…';}catch(e){message(e.message);}};
$('newGame').onclick=()=>{stop();resetExercise();$('reportPanel').hidden=true;$('importPanel').hidden=false;$('reportTitle').textContent='从一盘棋，找到下一步改进';history.replaceState(null,'',location.pathname);loadHistory().catch(e=>message(e.message));};
$('flip').onclick=()=>{flipped=!flipped;renderBoard();};
function step(delta){if(practice)return;cursor=Math.max(0,Math.min(activeStates().length-1,cursor+delta));renderBoard();}
$('prev').onclick=()=>{stop();step(-1);};$('next').onclick=()=>{stop();step(1);};
$('play').onclick=()=>{if(practice)return;if(playing){stop();return;}$('play').textContent='暂停';playing=setInterval(()=>{if(cursor>=activeStates().length-1)stop();else step(1);},900);};
$('reset').onclick=()=>{stop();cursor=0;renderBoard();};
$('actual').onclick=()=>{resetExercise();showExplanation();setLine(null);cursor=event?event.ply:0;renderBoard();};
document.addEventListener('keydown',e=>{if(!report||$('reportPanel').hidden||/INPUT|TEXTAREA|SELECT|BUTTON/.test(e.target.tagName))return;if(e.key==='ArrowLeft'||e.key==='ArrowRight'){e.preventDefault();stop();step(e.key==='ArrowLeft'?-1:1);}});
$('simple').onclick=()=>{$('simple').setAttribute('aria-pressed','true');$('deep').setAttribute('aria-pressed','false');$('technical').hidden=true;};
$('deep').onclick=()=>{$('simple').setAttribute('aria-pressed','false');$('deep').setAttribute('aria-pressed','true');$('technical').hidden=!event||practice;};
$('practice').onclick=()=>{resetExercise();practice=true;$('practice').hidden=true;$('answerForm').hidden=false;$('answer').value='';setLine(event.evidence[2]);showExplanation();$('answer').focus();};
$('hint').onclick=()=>{if(hintIndex<event.hints.length){$('hintText').textContent=event.hints[hintIndex++];attempts.hints++;}};
function updateAttempts(){$('attempts').textContent=`本次提交 ${attempts.tries} 次 · 提示 ${attempts.hints} 次 · ${attempts.revealed?'已揭晓':attempts.solved?(attempts.hints?'提示后完成':'独立完成'):'尚未完成'}`;}
$('reveal').onclick=()=>{practice=false;attempts.revealed=true;answerGeneration++;$('answerForm').hidden=true;$('practice').hidden=false;setLine(event.evidence[2]);showExplanation();updateAttempts();};
$('answerForm').onsubmit=async ev=>{ev.preventDefault();if(busy)return;busy=true;$('submitAnswer').disabled=true;$('answerFeedback').textContent='正在核对这个走法，未收录的答案会追加计算…';const generation=answerGeneration;
 try{const result=await api('/api/answer',{revision:report.revision,eventId:event.id,move:$('answer').value.trim().toLowerCase()});if(generation!==answerGeneration)return;
 $('answerFeedback').textContent=result.message;if(['accepted','rejected'].includes(result.status))attempts.tries++;if(result.status==='accepted')attempts.solved++;updateAttempts();answerEvidence=result.evidence||null;$('answerLine').hidden=!answerEvidence;
 }catch(e){if(generation===answerGeneration)$('answerFeedback').textContent=e.message+' 未将本次计为错误。';}finally{busy=false;$('submitAnswer').disabled=false;}};
$('answerLine').onclick=()=>{practice=false;$('answerForm').hidden=true;$('practice').hidden=false;showExplanation();setLine(answerEvidence);};
function download(name,text,type){const url=URL.createObjectURL(new Blob([text],{type}));const a=document.createElement('a');a.href=url;a.download=name;a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}
$('export').onclick=()=>download('chess-review-'+report.revision+'.json',JSON.stringify(report,null,2),'application/json');
$('exportPgn').onclick=()=>download('game.pgn',report.pgn,'application/x-chess-pgn');
$('deleteReport').onclick=async()=>{if(!confirm('删除这份本地报告？原始棋谱文件不受影响。'))return;try{await api('/api/delete',{revision:report.revision});$('newGame').click();}catch(e){message(e.message);}};
function renderDefense(){
 if(!report||auditJob)return;const ply=event?event.ply:cursor,audit=report.defenseAudits?.[String(ply)];
 const state=report.states[ply];$('defenseTarget').textContent=`验证对象：第 ${state.number} 回合${state.color==='white'?'白方':'黑方'}着法前的局面。`;$('verifyDefense').disabled=ply>=report.moves.length;
 $('defenseMessage').textContent=audit?audit.message+' '+(audit.limitation||''):'尚未进行全分支验证。';$('defenseDetails').hidden=!audit?.rows?.length;$('defenseRows').replaceChildren();
 if(audit)for(const row of audit.rows){const label={forced_mate:'可被强制将杀',survives_horizon:'此范围内免于短杀',unknown:'未完成'}[row.status];$('defenseRows').append(button(row.san+' · '+label,()=>{resetExercise();showExplanation();setLine(row.evidence);}));}
}
function renderMaterial(){
 const profile=event?.sacrifice||event?.recommendedSacrifice;$('materialDetails').hidden=!profile||practice;if(!profile)return;
 const branch=event.sacrifice?event.evidence[1]:event.evidence[2];$('materialMessage').textContent=(event.sacrifice?'实战走法：':'推荐走法：')+profile.message;$('materialRows').replaceChildren();
 for(const point of profile.ledger.trace)$('materialRows').append(button(`${point.ply} 半回合：${point.delta>0?'+':''}${point.delta} 子力分`,()=>{resetExercise();showExplanation();setLine(branch);cursor=Math.min(point.ply,branch.states.length-1);renderBoard();}));
}
$('verifyDefense').onclick=async()=>{
 if(!report||auditJob)return;const revision=report.revision,ply=event?event.ply:cursor;$('verifyDefense').disabled=true;$('cancelDefense').hidden=false;
 try{const started=await api('/api/defense',{revision,ply,horizon:Number($('horizon').value)});auditJob=started.jobId;$('defenseMessage').textContent='正在遍历合法防守并重放证书；预算不足的分支会保留未知。';
 while(auditJob){await new Promise(r=>setTimeout(r,300));const status=await api('/api/jobs/'+auditJob);
 if(status.status==='error'||status.status==='cancelled')throw Error(status.error);
 if(status.status==='complete'){auditJob=null;const revised=await api('/api/reports/'+status.revision);if(report.revision===revision&&!$('reportPanel').hidden){showReport(revised);const selectedEvent=revised.events.find(e=>e.ply===ply);if(selectedEvent)chooseEvent(selectedEvent);else{event=null;setLine(null);cursor=ply;renderBoard();renderDefense();}}break;}}
 }catch(e){$('defenseMessage').textContent=e.message;}finally{auditJob=null;$('verifyDefense').disabled=false;$('cancelDefense').hidden=true;}
};
$('cancelDefense').onclick=async()=>{if(auditJob)try{await api('/api/cancel',{jobId:auditJob});}catch(e){$('defenseMessage').textContent=e.message;}};
function describeExpected(c){
 const e=c.expected,side=e.attacker==='white'?'白方':'黑方';let description='';
 if(c.kind==='mate')description=`预期：${side}在 ${e.plies} 个半回合内${e.value?'可以':'无法'}强制将杀。`;
 if(c.kind==='legal')description=`预期：走法 ${e.move} ${e.legal?'合法':'不合法'}。`;
 if(c.kind==='material')description=`预期：相对起点，子力最低变化 ${e.minimum} 分，终点变化 ${e.final} 分。`+(e.terminal?`分支终局结果 ${e.terminal}。`:'')+(e.exchangeOpen===undefined?'':e.exchangeOpen?'终点仍在将军或可以直接回吃。':'终点没有将军或直接回吃；这不证明所有交换已结束。');
 if(c.kind==='defense')description=`预期：逐一验证走法后，对手随后 ${e.horizon} 个半回合的短杀威胁。`+(e.uniqueMove?`唯一免于短杀的走法为 ${e.uniqueMove}。`:'不作唯一防守判断。')+(e.survivors?`免于短杀的走法：${e.survivors.join('、')||'无'}。`:'')+(e.status==='not_applicable'?'此局面已终局或可申和，不适用。':'');
 return description+(c.negative?'这是反例，重点检查是否会产生过强结论。':'');
}
function displayCorpus(){
 corpusCase=corpus.cases[Number($('corpusSelect').value)];corpusCursor=0;
 $('corpusTitle').textContent=corpusCase.title;$('corpusSource').textContent=`来源：${corpusCase.source.reference} · ${corpusCase.split==='holdout'?'保留集':'开发集'} · ${corpusCase.sourceGroup}`;
 const review=corpusCase.latestReview;$('corpusStatus').textContent=review?`最近验收：${review.decision} · ${review.reviewer} · ${review.note}`:'待人工复核。程序检查通过不代表棋手已经验收。';
 $('corpusExpectedText').textContent=describeExpected(corpusCase);
 $('corpusExpected').textContent=JSON.stringify({类型:corpusCase.kind,预期:corpusCase.expected,演示走法:corpusCase.line,反例:corpusCase.negative},null,2);
 $('reviewNote').value='';for(const id of ['checkRules','checkDefense','checkWording'])$(id).checked=false;$('reviewDecision').value='needs_changes';$('corpusFeedback').textContent='';drawCorpusBoard();
}
function drawCorpusBoard(){const state=corpusCase.displayStates[corpusCursor],map=cells(state.fen);$('corpusBoard').replaceChildren();
 for(const rank of '87654321')for(const file of 'abcdefgh'){const sq=file+rank,p=map[sq],cell=document.createElement('div');cell.className='square'+((file.charCodeAt(0)-97+Number(rank))%2===0?' dark':'');cell.setAttribute('aria-label',sq+(p?' '+(p===p.toUpperCase()?'白':'黑')+pieceNames[p.toLowerCase()]:' 空格'));if(p)cell.innerHTML=pieces[p];const coord=document.createElement('span');coord.className='coord';coord.textContent=sq;cell.append(coord);$('corpusBoard').append(cell);}
 $('corpusTurn').textContent=(state.fen.split(' ')[1]==='w'?'白方':'黑方')+'走棋'+(state.san?' · '+state.san:'');$('corpusStep').textContent=`${corpusCursor} / ${corpusCase.displayStates.length-1}`;$('corpusPrev').disabled=corpusCursor===0;$('corpusNext').disabled=corpusCursor===corpusCase.displayStates.length-1;
}
function corpusSummary(){$('corpusSummary').textContent=`${corpus.cases.length} 个原始局面 · ${new Set(corpus.cases.map(c=>c.sourceGroup)).size} 个来源组 · ${corpus.cases.filter(c=>c.latestReview?.decision==='verified').length} 项本地人工验收通过。镜像仅用于回归。`;}
$('openCorpus').onclick=async()=>{try{corpus=await api('/api/corpus');$('corpusSelect').replaceChildren();corpus.cases.forEach((c,i)=>{const o=document.createElement('option');o.value=i;o.textContent=c.title;$('corpusSelect').append(o);});corpusSummary();$('importPanel').hidden=true;$('reportPanel').hidden=true;$('corpusPanel').hidden=false;$('reportTitle').textContent='人工验收题库';displayCorpus();}catch(e){message(e.message);}};
$('closeCorpus').onclick=()=>{$('corpusPanel').hidden=true;$('newGame').click();};$('corpusSelect').onchange=displayCorpus;
$('corpusPrev').onclick=()=>{corpusCursor--;drawCorpusBoard();};$('corpusNext').onclick=()=>{corpusCursor++;drawCorpusBoard();};
$('corpusForm').onsubmit=async ev=>{ev.preventDefault();const reviewedCase=corpusCase;try{const result=await api('/api/corpus-review',{caseId:reviewedCase.id,fingerprint:reviewedCase.fingerprint,reviewer:$('reviewer').value,note:$('reviewNote').value,decision:$('reviewDecision').value,checks:['checkRules','checkDefense','checkWording'].map(id=>$(id).checked)});reviewedCase.latestReview=result;corpusSummary();if(corpusCase!==reviewedCase)return;$('corpusFeedback').textContent='已保存具名验收记录，绑定当前题目版本。';$('corpusStatus').textContent=`最近验收：${result.decision} · ${result.reviewer}`;}catch(e){$('corpusFeedback').textContent=e.message;}};
(async()=>{try{const boot=await api('/api/bootstrap');token=boot.token;pieces=boot.pieces;await loadHistory();if(/^#[a-f0-9]{32}$/.test(location.hash))showReport(await api('/api/reports/'+location.hash.slice(1)));}catch(e){message('本地服务未就绪：'+e.message);}})();
