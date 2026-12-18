import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {test} from 'node:test'
const base=new URL('../',import.meta.url)
const java='app/src/main/java/dev/ruve/media/'
const read=p=>readFileSync(new URL(p,base),'utf8')
const compose=read(java+'RuveCompose.kt')
const main=read(java+'MainActivity.java')
const nav=read(java+'ModuleNav.java')
const manifest=read('app/src/main/AndroidManifest.xml')

test('notifications, SMS, find-phone and contacts keep distinct home routes',()=>{
 const routes={NOTICES:'phoneNotices',SMS:'sms',FINDPHONE:'findPhone',CONTACTS:'contacts'}
 for(const [id,key] of Object.entries(routes)) {
  assert.match(compose,new RegExp('(?:private )?const val '+id+' = "'+key+'"'))
  assert.match(compose,new RegExp('open\\('+id+'\\)'))
  assert.match(nav,new RegExp(id+'="'+key+'"'))
  assert.match(nav,new RegExp(id+'\\.equals\\(next\\)'))
 }
 assert.match(compose,/Уведомления и связь[\s\S]*open\(NOTICES\)[\s\S]*open\(SMS\)[\s\S]*Полезное[\s\S]*open\(FINDPHONE\)[\s\S]*open\(CONTACTS\)/)
})

test('Contacts URI grants, SMS composition, and listener permissions remain independent',()=>{
 assert.match(manifest,/\bREAD_CONTACTS\b/)
 assert.doesNotMatch(manifest, /\b(?:SEND_SMS|READ_SMS|RECEIVE_SMS|CALL_PHONE|RECEIVE_SENSITIVE_NOTIFICATIONS|QUERY_ALL_PACKAGES)\b/)
 for (const service of ['PhoneMediaPermission','PhoneNoticePermission']) {
  assert.match(manifest,new RegExp('android:name="dev\\.ruve\\.media\\.'+service+'"[\\s\\S]*?android:permission="android\\.permission\\.BIND_NOTIFICATION_LISTENER_SERVICE"'))
 }
 assert.equal((manifest.match(/<queries>/g)||[]).length,1)
 assert.match(manifest,/android.intent.action.PICK[\s\S]*com.android.contacts/)
 assert.match(main,/new android.content.ComponentName\(this,PhoneNoticePermission.class\)/)
 assert.match(read(java+'RuveRemoteContactsPage.kt'),/RequestPermission\(\)[\s\S]*Manifest.permission.READ_CONTACTS/)
 assert.doesNotMatch(read(java+'RuveContactsPage.kt'),/READ_CONTACTS|RequestPermission/)
})

test('notification listener has no payload extraction or arbitrary action and checks effective visibility',()=>{
 const source=read(java+'PhoneNoticePermission.java')
 for (const denied of ['extras','actions','getActiveNotifications','getNotifications','contentIntent','RemoteInput','getTitle','getText']) {
  const code=source.replace(/^\s*\/\/.*$/gm,'')
  assert.doesNotMatch(code,new RegExp('\\b'+denied+'\\b'))
 }
 assert.match(source,/getRanking[\s\S]*getLockscreenVisibilityOverride[\s\S]*VISIBILITY_PRIVATE[\s\S]*VISIBILITY_SECRET/)
 assert.match(compose,/Сигналы на ПК без текста уведомлений/)
})

test('foreground and stale-route guard apply before posting metadata',()=>{
 const con=read(java+'Connection.java')
 const notice=read(java+'PhoneNoticeRemote.java')
 assert.match(main,/phoneNotices\.configure\(connection,routeStamp\(\),active&&resumed&&hasWindowFocus\(\)&&!networkHold\.lost\(\)\)/)
 assert.match(notice,/phoneNoticeReport\([\s\S]*expected==epoch&&grant\(\)&&unlocked\(\)&&personalProfile\(\)/)
 assert.match(con,/phoneNoticeReport\([\s\S]*requestOver\("\/phone-notices\/report",body,false,4096,port,null,allowWrite\)/)
 assert.match(con,/try\(OutputStream out=c.getOutputStream\(\)\)\{if\(!allowWrite.getAsBoolean\(\)\)throw/)
})
