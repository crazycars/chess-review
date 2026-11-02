#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0
"""Generate a self-contained HTML review from verified PGN and coaching JSON."""
import argparse
import datetime
import hashlib
import html
import json
import re
from pathlib import Path
from chess_common import chess, load_game, label, snapshot
from move_notes import build_move_notes
from pieces import PIECE_SVG
from ui_text import LANGUAGES, REVIEW_UI, tr, assert_translated
from classify import annotate_rows
from opening import resolve as resolve_opening

def esc(value): return html.escape(str(value),quote=True)
def paragraphs(values): return ''.join('<p>'+esc(v)+'</p>' for v in values)

def build(pgn_path,review_path,out_dir,game_index=None,template_path=None,analysis_path=None):
    config=json.loads(Path(review_path).read_text(encoding='utf-8'))
    language=config.get('language','zh')
    if language not in LANGUAGES:raise ValueError('Unsupported language: %s (supported: %s)'%(language,', '.join(LANGUAGES)))
    translate=lambda text:tr(text,language,REVIEW_UI)
    def snap(board,move=None,san=''):
        state=snapshot(board,move,san)
        if language!='zh':state['turn']=translate(state['turn'])
        return state
    game,boards,moves,pgn=load_game(pgn_path,game_index)
    color=config['user_color']
    if color not in ['white','black']:raise ValueError('user_color must be white or black')
    user_color=color=='white'
    date=datetime.date.fromisoformat(config['archive_date']).isoformat()
    opponent=game.headers.get('Black' if user_color else 'White','Unknown')
    safe_opponent=re.sub(r'[^\w.\-]+','_',opponent,flags=re.UNICODE).strip('._')[:80] or 'Unknown'
    suffix=config.get('filename_suffix','')
    if suffix and not re.fullmatch(r'[A-Za-z0-9_-]{1,20}',suffix):raise ValueError('filename_suffix must be 1–20 ASCII letters, digits, underscores or hyphens')
    stem=date+'_'+safe_opponent+('_'+suffix if suffix else '')
    states=[snap(boards[0])]
    for i,move in enumerate(moves):states.append(snap(boards[i+1],move,label(boards[i],move)))
    lessons=[]
    for raw in config['lessons']:
        item=dict(raw);ply=item['ply']
        if isinstance(ply,bool) or not isinstance(ply,int) or ply<0 or ply>=len(boards):raise ValueError('Invalid lesson ply')
        board=boards[ply]
        if board.turn!=user_color:raise ValueError(f'Lesson at ply {ply} is not the user’s turn')
        for field in ['tag','title','summary','why','fix','habit','hint']:
            if not isinstance(item.get(field),str) or not item[field].strip():raise ValueError(f'Missing lesson {field}')
        count=item.get('actual_plies',4)
        if not isinstance(count,int) or count<1:raise ValueError('actual_plies must be a positive integer')
        item['number']=board.fullmove_number
        item['color']=color;item['side']=translate('白方' if user_color else '黑方')
        item['played']=board.san(moves[ply]) if ply<len(moves) else ''
        item['actualStates']=[snap(board)]+states[ply+1:min(ply+1+count,len(states))]
        item['actual']=[state['san'] for state in item['actualStates'][1:]]
        if not item.get('better'):raise ValueError('Each lesson requires at least one verified demonstration move')
        b=board.copy();item['betterStates']=[snap(b)]
        for san in item['better']:
            m=b.parse_san(san);lab=label(b,m);b.push(m);item['betterStates'].append(snap(b,m,lab))
            if '#' in san and not b.is_checkmate():raise ValueError(f'False mate notation in lesson ply {ply}: {san}')
            if '+' in san and not b.is_check():raise ValueError(f'False check notation in lesson ply {ply}: {san}')
        if item.get('assert_mate') and not b.is_checkmate():raise ValueError(f'Claimed mate is not mate at lesson ply {ply}')
        item['bestUci']=board.parse_san(item['better'][0]).uci()
        item['accepted']={item['bestUci']:item['fix']}
        for accepted in item.get('accepted_moves',[]):
            item['accepted'][board.parse_san(accepted['san']).uci()]=accepted['feedback']
        item['legal']=[]
        for m in board.legal_moves:
            b=board.copy();san=b.san(m);b.push(m)
            item['legal'].append({'uci':m.uci(),'san':san,'state':snap(b,m,san)})
        lessons.append(item)
    if not lessons:raise ValueError('At least one instructive lesson or verified position exercise is required')
    pieces=dict(PIECE_SVG)
    result=game.headers.get('Result','*')
    result_text=translate({'1-0':'白方获胜','0-1':'黑方获胜','1/2-1/2':'和棋','*':'结果未记录'}.get(result,'结果未记录'))
    white,black=game.headers.get('White','?'),game.headers.get('Black','?')
    user_name=white if user_color else black
    def rating(key):
        value=game.headers.get(key)
        return ' · '+value if value and value!='?' else ''
    uci_moves=[m.uci() for m in moves]
    opening_info=resolve_opening(dict(game.headers),uci_moves)
    meta={'white':white,'black':black,'white_rating':rating('WhiteElo'),'black_rating':rating('BlackElo'),
          'user_color':color,'user_name':user_name,'date':date,'stem':stem,
          'endLabel':result_text,'endDescription':config['ending'],
          'opening':opening_info.get('opening'),'eco':opening_info.get('eco'),
          'noteKey':'chess-review-'+date+'-'+hashlib.sha256((pgn+color).encode()).hexdigest()[:16]}
    analysis=None
    if analysis_path:
        analysis=json.loads(Path(analysis_path).read_text(encoding='utf-8'))
        book_plies=set()
        if opening_info.get('eco') or opening_info.get('opening'):
            book_plies={r['ply'] for r in (analysis.get('rows') or []) if r.get('is_user') and r.get('ply',99)<8}
        if analysis.get('accuracy') is None:
            annotate_rows(analysis,book_plies=book_plies)
        meta['accuracy']=analysis.get('accuracy')
        meta['classification_counts']=analysis.get('classification_counts')
    move_notes=build_move_notes(boards,moves,lessons,color,analysis=analysis,language=language)
    # Per-position evaluation series (index aligns with states), White POV: + means White is
    # better, - means Black is better — the standard analysis-UI convention. Refined engine
    # values are used where available; mate scores pass through as mate.
    evals=[]
    if analysis:
        rows_by_ply={row['ply']:row for row in analysis.get('rows') or []}
        for i in range(len(moves)+1):
            source=None
            if i==0:
                first=rows_by_ply.get(0) or {}
                source=first.get('before_refined') or first.get('before')
            else:
                row=rows_by_ply.get(i-1)
                if row:source=row.get('after_refined') or row.get('after')
            if not source:
                evals.append(None);continue
            white_to_move=states[i].get('color')=='white'
            cp=source.get('cp');mate=source.get('mate')
            evals.append({
                'cp':(cp if white_to_move else -cp) if cp is not None else None,
                'mate':(mate if white_to_move else -mate) if mate is not None else None,
            })
    data={'meta':meta,'states':states,'lessons':lessons,'moveNotes':move_notes,'evals':evals,'pieces':pieces,'pgn':pgn}
    template_file=Path(template_path) if template_path else Path(__file__).resolve().parent.parent/'assets/review-template.html'
    template=translate(template_file.read_text(encoding='utf-8'))
    assert_translated(template,language,'review template',REVIEW_UI)
    link=game.headers.get('Link','')
    link_html='<a href="'+esc(link)+'" target="_blank" rel="noopener noreferrer">'+esc(translate('打开原对局 ↗'))+'</a>' if re.match(r'^https?://',link,re.I) else ''
    plan=''.join('<li><strong>'+esc(x['title'])+'</strong> '+esc(x['text'])+'</li>' for x in config['training'])
    timecontrol=game.headers.get('TimeControl','?')
    if re.fullmatch(r'\d+\+\d+',timecontrol):
        base,inc=map(int,timecontrol.split('+'));timecontrol=translate(f'{base/60:g} 分钟 + 每步 {inc} 秒')
    elif re.fullmatch(r'\d+',timecontrol):
        timecontrol=translate(f'{int(timecontrol)/60:g} 分钟 · 无加秒')
    accuracy=meta.get('accuracy')
    accuracy_text=('%s%%' % accuracy) if accuracy is not None else '—'
    accuracy_pct=str(int(round(float(accuracy)))) if accuracy is not None else '0'
    opening_bits=[b for b in [opening_info.get('eco'),opening_info.get('opening')] if b]
    opening_text=' · '.join(opening_bits) if opening_bits else translate('开局未识别')
    replacements={'PAGE_TITLE':translate(date+' · 对阵 '+opponent+' · 复盘笔记'),'DATE':date+' · '+config.get('timezone',''),
      'WHITE':white,'BLACK':black,'USER_META':translate('我执白' if user_color else '我执黑')+rating('WhiteElo' if user_color else 'BlackElo'),
      'OPPONENT_META':translate('对手'+('执黑' if user_color else '执白'))+rating('BlackElo' if user_color else 'WhiteElo'),
      'TIME_CONTROL':timecontrol,'RESULT':result+' · '+result_text,
      'ACCURACY':accuracy_text,'ACCURACY_PCT':accuracy_pct,'OPENING':opening_text,'INTRO':config['intro'],
      'NOTES_PROMPT':config.get('notes_prompt') or translate('这盘漏看了什么？下一盘最先提醒自己的一件事是什么？'),
      'REVIEW_GUIDE':config['review_guide'],'PROVENANCE':config['provenance'],'DATE_NOTE':config['date_note']}
    for key,value in replacements.items():template=template.replace('@@'+key+'@@',esc(value))
    for key,value in {'OVERVIEW':paragraphs(config['overview']),'STRENGTHS':paragraphs(config['strengths']),'TRAINING':plan,'GAME_LINK':link_html}.items():
        template=template.replace('@@'+key+'@@',value)
    # Escape closing script tags and JS line separator characters in untrusted PGN names/comments.
    serialized=json.dumps(data,ensure_ascii=False).replace('</','<\\/').replace('\u2028','\\u2028').replace('\u2029','\\u2029')
    template=template.replace('/*__GAME_DATA__*/',serialized)
    if re.search(r'@@[A-Z_]+@@',template):raise ValueError('Unresolved template placeholder')
    out=Path(out_dir);out.mkdir(parents=True,exist_ok=True)
    html_path=out/(stem+'.html');pgn_out=out/(stem+'.pgn')
    if html_path.exists():
        raise FileExistsError(f'{html_path} already exists. Use an empty staging directory, or obtain authorization to replace this specific review.')
    if pgn_out.exists() and pgn_out.read_text(encoding='utf-8')!=pgn:raise FileExistsError(f'{pgn_out} contains another PGN.')
    html_path.write_text(template,encoding='utf-8');pgn_out.write_text(pgn,encoding='utf-8')
    return {'html':str(html_path),'pgn':str(pgn_out),'positions':len(states),'lessons':len(lessons),'user_color':color}

def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('pgn');p.add_argument('review_json');p.add_argument('--out-dir',required=True);p.add_argument('--game',type=int)
    p.add_argument('--analysis',help='Optional analysis.json from analyze_game.py for quality tags on user moves')
    a=p.parse_args();print(json.dumps(build(a.pgn,a.review_json,a.out_dir,a.game,analysis_path=a.analysis),ensure_ascii=False))
if __name__=='__main__':main()
