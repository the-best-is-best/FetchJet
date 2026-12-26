import os, traceback
from corehost import Core, CheckFailed, ENUMS, install_fake_ytdlp
from test_hidden import chrome_of, pin_alert, type_pin, KIND, STATE, LIST, TITLE
from test_settings import row
from test_bridge import ALERT
PIN_VALUE='135790'
core=Core('immediate-playlist',before_start=install_fake_ytdlp)
ids=set(); pkey=''
actions={n:i for i,n in enumerate(ENUMS['RowActionCode'])}
def rows(kind='TASK'):
    return [r for r in core.rows('tasks') if r.get('kind',0)==KIND[kind]]
def rowmap():
    return {r.get('id'):r for r in rows()}
def group():
    return next((r for r in rows('GROUP') if r.get('id')==pkey),None)
def normal_tasks():
    return {t['id']:t for t in core.tasks() if t['id'] in ids}
def brief_rows():
    return [(r.get('id'),r.get('stateLine'),r.get('action'),r.get('completed',False),r.get('checked',False)) for r in core.rows('tasks') if r.get('id') in ids or r.get('id')==pkey]
def snapshot(label):
    c=chrome_of(core)
    print(label, 'hidden',bool(c['hiddenOpen']),'playlist',bool(c['playlistOpen']),'canPause',bool(c['playlistCanPause']),'canResume',bool(c['playlistCanResume']),'visible',brief_rows(),'normal',[(k,t.get('status')) for k,t in normal_tasks().items()],flush=True)
def await_check(label,predicate,timeout=30):
    try:
        value=core.wait_for(label,predicate,timeout)
    except CheckFailed:
        snapshot('TIMEOUT '+label); raise
    core.check(label,bool(value)); snapshot('PASS '+label)
def open_pin_dialog():
    core.action('OpenSettings')
    core.wait_for('more.hidden entry',lambda:any(r.get('id')=='more.hidden' for r in core.rows('moreRows')),10)
    core.action('SettingClick',id='more.hidden')
    core.wait_for('PIN prompt',lambda:pin_alert(core),10)
def unlock_and_group():
    open_pin_dialog(); type_pin(core,PIN_VALUE)
    await_check('PIN unlock publishes hidden group',lambda:pin_alert(core) is None and chrome_of(core)['hiddenOpen'] and not chrome_of(core)['playlistOpen'] and group(),30)
def hidden_exact():
    return bool(ids) and len(ids)==3 and set(rowmap())==ids and chrome_of(core)['hiddenOpen'] and chrome_of(core)['playlistOpen']
def normal_completed():
    m=normal_tasks()
    return set(m)==ids and len(m)==3 and all(t.get('status')=='COMPLETED' for t in m.values())
def lock_and_normal():
    core.action('HiddenLock')
    await_check('normal group and all three completed task IDs restored after lock',lambda:not chrome_of(core)['hiddenOpen'] and group() and normal_completed(),30)
try:
    # Establish fresh synthetic six-digit lock, and wait for actual published state.
    open_pin_dialog(); type_pin(core,PIN_VALUE)
    core.wait_for('confirm PIN prompt',lambda:(pin_alert(core) or {}).get('inputLabel')==core.strings()['hiddenConfirmPin'],15)
    type_pin(core,PIN_VALUE)
    await_check('fresh PIN set and hidden screen opens',lambda:pin_alert(core) is None and chrome_of(core)['hiddenOpen'],20)
    core.action('HiddenLock'); await_check('hidden screen closed',lambda:not chrome_of(core)['hiddenOpen'],10)
    core.action('ShowAddDialog',show=False); core.action('SetUrl',text=LIST); core.action('ShowAddDialog',show=True)
    core.wait_for('synthetic playlist metadata',lambda:(core.snapshot('addMedia') or {}).get('state',0)==STATE['PLAYLIST'],30)
    core.action('TogglePlaylistEntry',index=3,selected=False); core.action('SetPlaylistQuality',quality=4)
    # Immediate only: no future ScheduleQuick. Fake source serves loopback throttled bytes.
    core.action('StartDownload')
    tasks=core.wait_for('exactly three live playlist tasks',lambda:(p if len(p:=[t for t in core.tasks() if t.get('playlistId')])==3 and any(t.get('status')=='DOWNLOADING' for t in p) else None),60)
    ids={t['id'] for t in tasks}; assert len(ids)==3 and len({t['playlistId'] for t in tasks})==1
    pkey='pl:'+tasks[0]['playlistId']
    await_check('normal playlist group present; download actually in progress',lambda:group() and set(normal_tasks())==ids and any(t.get('status')=='DOWNLOADING' for t in normal_tasks().values()) and all(t.get('status')!='COMPLETED' for t in normal_tasks().values()),20)
    core.action('RowCheck',id=pkey,checked=True)
    await_check('normal group selection is published',lambda:group() and group().get('checked'),10)
    core.action('HideChecked')
    notice_kind=ALERT['HIDDEN_NOTICE']
    notice=core.wait_for('first encryption consent notice',lambda:next((a for a in core.rows('alerts') if a.get('kind')==notice_kind),None),10)
    core.check('real first encryption notice displayed',notice.get('title')==core.strings()['hiddenNoticeTitle'],notice)
    core.action('AlertConfirm',kind=notice_kind,checked=False)
    await_check('normal group and all three task IDs absent after hide',lambda:not group() and not normal_tasks() and not chrome_of(core)['hiddenOpen'],30)
    unlock_and_group()
    core.action('RowClick',id=pkey,control=False,shift=False)
    await_check('hidden playlist shows exactly three distinct live row IDs',lambda:hidden_exact() and chrome_of(core)['playlistCanPause'] and not any(r.get('completed') for r in rowmap().values()) and not any('Starts ' in r.get('stateLine','') for r in rowmap().values()),25)
    core.action('PlaylistPauseAll')
    await_check('all three nonempty visible hidden rows paused and resume offered',lambda:hidden_exact() and chrome_of(core)['playlistCanResume'] and not chrome_of(core)['playlistCanPause'] and all(r.get('stateLine','').startswith(core.strings()['homeFilterPaused']) and r.get('action')==actions['RESUME'] and not r.get('completed') for r in rowmap().values()),45)
    core.action('PlaylistResumeAll')
    await_check('all three actual visible rows completed and 100 percent',lambda:hidden_exact() and all(r.get('completed') and r.get('percent')=='100%' for r in rowmap().values()) and not chrome_of(core)['playlistCanResume'] and not chrome_of(core)['playlistCanPause'],240)
    core.action('ClosePlaylist'); await_check('back from playlist to hidden group',lambda:chrome_of(core)['hiddenOpen'] and not chrome_of(core)['playlistOpen'] and group(),20)
    core.action('RowClick',id=pkey,control=False,shift=False); await_check('all three completed hidden rows reopened',lambda:hidden_exact() and all(r.get('completed') for r in rowmap().values()),20)
    core.action('UnhideGroup'); await_check('UnhideGroup publishes normal tasks and empties hidden playlist',lambda:chrome_of(core)['hiddenOpen'] and not chrome_of(core)['playlistOpen'] and not group() and not (ids & set(rowmap())) and normal_completed(),45)
    lock_and_normal()
    core.action('RowCheck',id=pkey,checked=True); await_check('reselect normal group for second hide',lambda:group() and group().get('checked'),10)
    core.action('HideChecked'); await_check('second hide removes exact normal IDs and group',lambda:not group() and not normal_tasks() and not chrome_of(core)['hiddenOpen'],45)
    unlock_and_group()
    core.action('RowCheck',id=pkey,checked=True); await_check('hidden group row checked before UnhideChecked',lambda:chrome_of(core)['hiddenOpen'] and group() and group().get('checked'),15)
    core.action('UnhideChecked'); await_check('UnhideChecked publishes all three normal tasks and clears hidden rows',lambda:chrome_of(core)['hiddenOpen'] and not group() and not (ids & set(rowmap())) and normal_completed(),45)
    lock_and_normal()
    core.check('both unhide paths retained exact completed identities',normal_completed())
except Exception as exc:
    core.check('immediate fixture completed',False,repr(exc)); traceback.print_exc(); snapshot('FINAL ERROR')
finally:
    core.finish()
