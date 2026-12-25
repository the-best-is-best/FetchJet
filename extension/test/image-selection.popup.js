"use strict";
const assert=require("node:assert/strict");
const fs=require("node:fs");
const vm=require("node:vm");
const requests=[];
let response={handedOff:true},generation="doc-1",activeTab=11;
const images=[1,2,3].map(id=>({id,url:"https://img.example/"+id+".jpg",width:100,height:100,group:"g"}));
function node(){
  return {children:[],dataset:{},checked:false,disabled:false,addEventListener(){},
    append(...children){this.children.push(...children)},replaceChildren(...children){this.children=children},
    querySelectorAll(tag){return this.children.flatMap(c=>c.children||[]).filter(c=>c.type===tag||tag==="input"&&c.type==="checkbox")}};
}
const elements={};
const document={addEventListener(){},getElementById:id=>elements[id]??=node(),createElement:()=>node()};
const chrome={runtime:{sendMessage:async m=>{
  if(m.action==="getPageImagesSnapshot")return {generation,images};
  requests.push(JSON.parse(JSON.stringify(m)));
  if(response instanceof Error)throw response;
  return response;
}}};
const box={chrome,document,console,URL,Set,Map,Promise,fjT:(key,args)=>key+(args?.n??"")};
vm.createContext(box);
vm.runInContext(fs.readFileSync(__dirname+"/../popup.js","utf8"),box);
const run=s=>vm.runInContext(s,box);
const open=()=>run("openImages({id:"+activeTab+",url:'https://example.org/page'})");
const pick=id=>run("imageSelected=new Set(["+id+"]);imageSelectionCount()");
(async()=>{
  await open();pick(1);await run("sendSelectedImages()");
  assert.deepEqual(requests[0].ids,[1]);
  assert.equal(elements.imageSend.disabled,true);
  pick(2);assert.equal(elements.imageSend.disabled,false,"unsubmitted disjoint image should remain sendable");
  await run("sendSelectedImages()");
  assert.deepEqual(requests[1].ids,[2]);
  pick(1);assert.equal(elements.imageSend.disabled,true,"prior handoff must remain blocked");
  await run("sendSelectedImages()");assert.equal(requests.length,2);
  response=new Error("timeout");
  pick(3);await run("sendSelectedImages()");assert.equal(requests.length,3);
  pick(3);assert.equal(elements.imageSend.disabled,true);
  await open();
  assert.equal(elements.imageList.querySelectorAll("input").filter(e=>e.disabled).length,3);
  generation="doc-2";response={ok:true,accepted:1};await open();pick(1);
  assert.equal(elements.imageSend.disabled,false);await run("sendSelectedImages()");assert.equal(requests.length,4);
  generation="doc-2";activeTab=22;await open();pick(2);
  assert.equal(elements.imageSend.disabled,false);await run("sendSelectedImages()");assert.equal(requests[4].tabId,22);
  generation="doc-3";response={handedOff:true};await open();pick(1);
  const pending=run("sendSelectedImages()");pick(2);await pending;
  assert.equal(elements.imageSend.disabled,false,"selection changed during handoff remains available");
  assert.deepEqual(requests[5].ids,[1]);
  run("selectImages(true)");
  assert.deepEqual(JSON.parse(run("JSON.stringify([...imageSelected])")),[2,3]);
  assert.equal(requests.length,6,"never auto-send a newly selected image");
  console.log("popup disjoint recovery and per-image duplicate protection passed");
})().catch(e=>{console.error(e);process.exitCode=1});
