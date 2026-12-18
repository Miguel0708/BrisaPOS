const fs=require("fs"),assert=require("assert")
const Utilities={getUuid:()=>require('crypto').randomUUID()}
const SpreadsheetApp={flush(){}}
class Sheet {
 constructor(data){this.data=data}
 getSheetId(){return 1}
 getDataRange(){return {getValues:()=>this.data}}
 getMaxRows(){return 1000}
 getLastRow(){return this.data.length}
 setFrozenRows(){}
 getRange(a,b,n,m){
 if(a==='A1') return {getValue:()=>this.data[0][0],setValue:v=>this.data[0][0]=v}
 return {getValues:()=>this.data.map(r=>r.slice()),setValues:v=>this.data=v,clearContent:()=>{}}
 }
}
eval(fs.readFileSync('Brisa-Drive.txt','utf8')+`
let tab=new Sheet([[...HEAD,'Archivado','ID Brisa'],['0001','Café','Café','001',10,20,12,2,'','']])
let tabs={[META]:new Sheet([['NUEVO']])}
TABLES.forEach(n=>tabs[n]=new Sheet([]))
const ss={getSheets:()=>[tab],getSheetByName:n=>tabs[n]}
const read=()=>sync(ss,'1',{op:'read'})
const write=(rev,book)=>sync(ss,'1',{op:'write',rev,book})
assert(read().empty)
let events={a:JSON.stringify(['a','Venta',Date.now(),'test',2000,'Efectivo','Café','NIO',2000,1]),b:JSON.stringify(['a','Gasto','2026-01-01','test',500,'Pago al banco','']),c:JSON.stringify(['a','Cierre','2026-01-01','test',2000,'Caja cuadrada',0,1500,0,0,0,0,500,0])}
assert(write('',{v:2,hub:id(),items:[],events}).ok)
let a=read(),b=read()
assert(a.rev===b.rev && stock(a.book.items[0])===12)
a.book.items[0][11].push([id(),0,1])
assert(write(a.rev,a.book).ok)
assert(write(b.rev,b.book).conflict)
assert(tab.data[1][6]===11)
tab.data[1][5]=25
assert(write(read().rev,read().book).ok)
assert(read().book.items[0][6]===2500)
tab.data[1][6]=10
assert(stock(read().book.items[0])===10)
assert(tabs.Ventas.data[1][3]===20 && tabs.Cierres.data[1][5]===15 && tabs.Gastos.data[1][3]===5)
tab.data.pop()
let old=read()
assert(tab.data[1][6]===10)
tab.data[1][9]=''
tab.data[1][6]=12
assert.throws(read,/Stock guardado/)
tab.data[1][6]=10
let next=read()
assert(next.book.items.length===1 && tab.data[1][9]===old.book.items[0][0] && stock(next.book.items[0])===10)
assert.deepEqual(old.book.events,next.book.events)
tab.data.push(tab.data[1].slice())
tab.data[2][9]=''
assert.throws(read,/dupliques/)
ss.insertSheet=n=>tabs[n]=Object.assign(new Sheet([['']]),{hideSheet(){}})
const hub=next.book.hub
const crypto=require("crypto")
Utilities.base64Encode=b=>b.toString("base64")
Utilities.computeDigest=(_,v)=>crypto.createHash('sha256').update(v).digest()
Utilities.DigestAlgorithm={}
Utilities.Charset={}
const q={op:'publish',hub,rev:'',data:'x'.repeat(250),admins:[Utilities.computeDigest(null,"proof").toString('base64')]}
assert(team40(ss,{op:'team'}).rev==='')
let rev=team40(ss,q).rev
assert(team40(ss,{op:'team'}).data===q.data)
assert.throws(()=>team40(ss,q),/otra caja/)
q.rev=rev
q.proof='wrong'
assert.throws(()=>team40(ss,q),/administrador/)
q.proof='proof'
assert(team40(ss,q).rev!==rev)
const ContentService={MimeType:{JSON:"json"},createTextOutput:t=>({setMimeType:()=>JSON.parse(t)})}
const PropertiesService={getScriptProperties:()=>({getProperties:()=>({key:"sample",file:"doc",tab:"1"})})}
const LockService={getScriptLock:()=>({tryLock:()=>true,hasLock:()=>true,releaseLock:()=>{}})}
SpreadsheetApp.openById=()=>ss
const post=q=>doPost({postData:{contents:JSON.stringify(q)}})
assert(!post({op:"team",key:"wrong"}).ok)
const snapshot=post({op:"team",key:"sample"})
assert(snapshot.ok && snapshot.data===q.data && !snapshot.admins)
assert(!post({...q,rev:snapshot.rev,key:"sample",proof:"wrong"}).ok)
assert(post({...q,rev:snapshot.rev,key:"sample",proof:"proof"}).ok)
tab.data.pop()
assert(post({op:"read",key:"sample"}).book.hub===hub)
let incoming=read()
const item=[1,id(),'Café',3,500,500,0,1500,1500,1500]
ss.insertSheet=n=>tabs[n]=new Sheet([])
incoming.book.events.d=JSON.stringify(['a','Recepción','2026-01-01','ana',1500,'=SUM(1)','3 x Café',1234,'Fac1',JSON.stringify([item])])
incoming.book.events.e=JSON.stringify(['a','Venta',1234,'ana',-500,'Efectivo','Devolución','NIO',-500,4,0,0,JSON.stringify([item]),1])
assert(write(incoming.rev,incoming.book).ok)
assert(tabs.Ventas.data[2][3]===-5)
const entries=tabs['Recepciones Brisa 4.2'].data
assert(entries[1][3]==="'=SUM(1)")
assert.deepEqual(entries[1].slice(4),['Fac1','Café',3,5,15])
const latest=read()
assert(write(latest.rev,latest.book).ok)
assert(tabs['Recepciones Brisa 4.2'].data.length===2)
console.log("Brisa 4.2 endpoint OK")
`)
