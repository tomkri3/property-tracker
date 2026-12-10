/* house-dossier/1 renderer. Everything visible comes from the embedded dossier JSON; fixed UI strings live in UI below. */
(function(){
'use strict';
var $=function(id){return document.getElementById(id)};
var esc=function(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;')};
var safe=function(name,fn){try{fn()}catch(e){try{console.error(name,e)}catch(_){}}};
var D=null;try{D=JSON.parse($('dossier').textContent)}catch(e){try{console.error('dossier',e)}catch(_){}}
D=D||{};
var N=D.narrative||{},DATA=D.data||{},R=D.resolved||{},META=N.meta||{};
var SLUG=META.slug||'house';
var lang='en',mode='facts';
var fmt=function(n){return Math.round(n).toLocaleString('cs-CZ')};
var isObj=function(o){return o&&typeof o==='object'&&!Array.isArray(o)};
var tx=function(o){return isObj(o)?(o[lang]!==undefined&&o[lang]!==''?o[lang]:o.en):(o==null?'':o)};
var t2=function(en,cs){return lang==='cs'?cs:en};

/* ---------- fixed UI strings (en, cs) ---------- */
var UI={
'nav.map':['Map','Mapa'],'nav.claims':['Listing vs record','Inzerát vs. záznam'],'nav.flags':['Red flags','Rizika'],'nav.risks':['Scorecard','Přehled rizik'],'nav.legal':['Legal','Právní stav'],'nav.energy':['Energy','Energie'],'nav.market':['Market','Trh'],'nav.hood':['Area','Okolí'],'nav.checklist':['Checklist','Checklist'],'nav.questions':['Questions','Dotazy'],'nav.assessment':['Assessment','Hodnocení'],'nav.sources':['Sources','Zdroje'],
'sec.claims':['Listing vs record','Inzerát vs. záznam'],'sec.flags':['Red flags, ranked','Hlavní rizika, seřazená'],'sec.risks':['Risk scorecard','Přehled rizik'],'sec.legal':['Legal and cadastre','Právní stav a katastr'],'sec.energy':['Building and energy','Budova a energie'],'sec.market':['Market','Trh'],'sec.hood':['Neighbourhood and daily life','Okolí a každodenní život'],'sec.checklist':['Due-diligence checklist','Checklist před koupí'],'sec.questions':['Questions for the seller or agent','Dotazy na prodávajícího nebo makléře'],'sec.assessment':['Assessment','Hodnocení'],'sec.sources':['Sources and method','Zdroje a metoda'],
'lang':['Language','Jazyk'],'mode':['Mode','Režim'],'facts':['Facts','Fakta'],'assess':['Assessment','Hodnocení'],'asLbl':['Assessment: ','Hodnocení: '],
'na':['Not available for this property.','Pro tuto nemovitost není k dispozici.'],
'claims.intro':['What the advertisement says, what the public registers and the photos show, and whether the two agree. Listing statements are paraphrased claims, not facts.','Co tvrdí inzerát, co ukazují veřejné rejstříky a fotografie a zda si odpovídají. Údaje z inzerátu jsou jen parafrázovaná tvrzení.'],
'risks.intro':['Levels are for the plot itself. "Verified" means an official service was queried for this exact point; most hazard maps are coarse and are not a parcel-level opinion.','Úrovně platí pro samotný pozemek. „Ověřeno“ znamená, že byla dotázána oficiální služba pro tento přesný bod; většina map rizik je hrubá a nenahrazuje stanovisko k parcele.'],
'th.topic':['Topic','Téma'],'th.listing':['Listing says','Inzerát tvrdí'],'th.record':['Record / photos','Záznam / fotografie'],'th.status':['Status','Stav'],'th.risk':['Risk','Riziko'],'th.level':['Level','Úroveň'],'th.evidence':['Evidence','Doklady'],'th.source':['Source','Zdroj'],'th.conf':['Confidence','Jistota'],'th.parcel':['Parcel','Parcela'],'th.role':['Role','Role'],'th.lv':['LV','LV'],'th.m2':['m²','m²'],'th.druh':['Land type','Druh pozemku'],'th.note':['Note','Poznámka'],
'st.matches':['matches','odpovídá'],'st.contradicts':['contradicts','odporuje'],'st.unverified':['unverified','neověřeno'],'st.partly':['partly','částečně'],
'lv.high':['High','Vysoké'],'lv.medium-high':['Medium-high','Střední až vysoké'],'lv.medium':['Medium','Střední'],'lv.low-medium':['Low-medium','Nízké až střední'],'lv.low':['Low','Nízké'],'lv.unknown':['Unknown','Neznámé'],
'legal.parcelsTitle':['Parcels and neighbours','Parcely a okolní'],'legal.parcelsCount':['{n} parcels','{n} parcely'],
'reg.title':['Land registry, signed-in view','Katastr nemovitostí, přihlášený náhled'],'reg.pendingTitle':['Pending: owner, liens, easements, transaction history','Čeká na kontrolu: vlastník, zástavy, věcná břemena, historie převodů'],'reg.pendingText':['Not yet known. The public land-registry pages show owner names, encumbrances, other entries, proceedings and prices only after CAPTCHA or login. To be filled in after reading the LV of the house and of the access parcels.','Zatím neznámé. Veřejné stránky katastru zobrazují jména vlastníků, omezení vlastnického práva, jiné zápisy, řízení a ceny až po CAPTCHA nebo přihlášení. Doplnit po přečtení LV domu a parcel příjezdu.'],
'energy.photosTitle':['What the photos show (text only)','Co ukazují fotografie (jen text)'],'energy.calcTitle':['Energy cost calculator','Kalkulačka nákladů na energie'],'energy.assump':['Model and assumptions','Model a předpoklady'],'energy.renoTitle':['Renovation options','Možnosti úprav'],
'th.measure':['Measure','Opatření'],'th.cost':['Cost, CZK','Cena, Kč'],'th.saving':['Saving','Úspora'],'th.payback':['Payback','Návratnost'],'th.subsidy':['Subsidy','Podpora'],
'calc.n':['Household size','Počet osob v domácnosti'],'calc.q':['Envelope quality (heat demand)','Kvalita obálky (potřeba tepla)'],'calc.price':['All-in electricity price, CZK/kWh incl. VAT','Cena elektřiny celkem, Kč/kWh vč. DPH'],'calc.fixed':['Fixed charges, CZK/month','Fixní platby, Kč/měsíc'],'calc.dhw':['Hot water','Teplá voda'],'calc.pv':['PV system, kWp (0 = none)','FVE, kWp (0 = žádná)'],'calc.boiler':['Electric boiler (today)','Elektrický bojler (dnes)'],'calc.hp':['Heat-pump water heater','Tepelné čerpadlo na ohřev vody'],'calc.permonth':['CZK per month','Kč měsíčně'],'calc.peryear':['CZK per year','Kč ročně'],'calc.heating':['Heating','Vytápění'],'calc.hotwater':['Hot water','Teplá voda'],'calc.appl':['Appliances','Spotřebiče'],'calc.fixedc':['Fixed charges','Fixní platby'],'calc.pvsave':['PV saving','Úspora z FVE'],'calc.model':['Model','Model'],'calc.claim':["Seller's claim",'Tvrzení prodávajícího'],'calc.elec':['Electricity','Elektřina'],'calc.fixedS':['Fixed','Fixní'],'calc.pvS':['PV','FVE'],'calc.total':['Total','Celkem'],'calc.year':['year','rok'],'calc.month':['month','měsíc'],'calc.czkmo':['CZK/mo','Kč/měs'],
'market.read':['Comparables read in detail','Prostudované srovnatelné nabídky'],'market.context':['Context','Souvislosti'],'th.loc':['Location','Místo'],'th.askprice':['Asking price, CZK','Nabídková cena, Kč'],'th.usable':['Usable m²','Užitná m²'],'th.plot':['Plot m²','Pozemek m²'],'th.ppm':['CZK/m²','Kč/m²'],'th.shows':['What the page shows','Co stránka uvádí'],
'chart.measure':['Chart measure','Zobrazená veličina'],'chart.price':['Price','Cena'],'chart.area':['usable area, m²','užitná plocha, m²'],'chart.ypm':['asking price, CZK per m²','nabídková cena, Kč za m²'],'chart.yp':['asking price, CZK','nabídková cena, Kč'],'chart.ask':['asking price','nabídková cena'],'chart.subject':['subject','posuzovaný dům'],'chart.read':['read comparable','prostudovaná nabídka'],'chart.hint':['Hover or tap a dot.','Najeďte nebo klepněte na bod.'],'chart.subjectIs':['Subject','Posuzovaný dům'],'chart.label':['Scatter of asking prices','Bodový graf nabídkových cen'],'chart.median':['{p} {lo}–{hi} m² median','{p} {lo}–{hi} m², medián'],'chart.okres':['{o} district','okres {o}'],
'assess.intro':['This section interprets the findings. It does not recommend a price and does not say whether to buy.','Tato část interpretuje zjištění. Nedoporučuje cenu a neříká, zda koupit.'],'assess.risks':['The main risks','Hlavní rizika'],'assess.conds':['Conditions under which the purchase makes sense','Za jakých podmínek má koupě smysl'],'assess.neg':['Negotiation points backed by findings','Body pro jednání opřené o zjištění'],'th.point':['Point','Bod'],'th.evid':['Evidence','Doklad'],
'ck.intro':['Each item: what to get or do, why, and a rough cost where known (estimates). Ticks are saved per person if the page can reach your account, otherwise in this browser.','U každé položky: co získat nebo udělat, proč a orientační cena, je-li známa (odhady). Zaškrtnutí se ukládají k vašemu účtu, pokud to stránka umožní, jinak v tomto prohlížeči.'],'ck.cost':['Rough cost','Orientační cena'],'ck.db':['saved to your account','uloženo do vašeho účtu'],'ck.local':['saved in this browser','uloženo v tomto prohlížeči'],'ck.mem':['not saved','neukládá se'],'ck.of':['of','z'],'ck.done':['done','hotovo'],
'src.gaps':['Could not be checked online','Nebylo možné ověřit online'],
'footer.default':['Compiled {d}. Names of private persons are deliberately omitted.','Zpracováno {d}. Jména soukromých osob jsou záměrně vynechána.'],'footer.tpl':['Template house-dossier/1 · generated {d}','Šablona house-dossier/1 · vygenerováno {d}'],
'map.plot':['Plot','Pozemek'],'map.hood':['Neighbourhood','Okolí'],'map.reset':['Reset','Obnovit'],'map.zin':['Zoom in','Přiblížit'],'map.zout':['Zoom out','Oddálit'],'map.label':['Map of the plot and neighbourhood','Mapa pozemku a okolí'],'map.colour':['Colour parcels by','Barva parcel podle'],'map.byrole':['Role','Role'],'map.byowner':['Owner','Vlastník'],
'map.hint':['Tap a parcel, amenity or price marker for details. Zoom with the buttons, ctrl + wheel or pinch; drag to move.','Klepněte na parcelu, vybavenost nebo cenu. Přibližte tlačítky, ctrl + kolečkem nebo štípnutím; tažením posouvejte.'],
'map.noattr':['Map data','Mapová data'],'map.links.aerial':['aerial','letecká'],'map.links.kn':['Land registry (Nahlížení do KN)','Nahlížení do KN'],'map.links.cgs':['ČGS maps (search {lat}, {lon})','mapy ČGS (hledat {lat}, {lon})'],
'ly.parcels':['Parcels','Parcely'],'ly.routes':['Access routes','Příjezdové trasy'],'ly.buildings':['Buildings','Budovy'],'ly.land':['Land use','Využití území'],'ly.forest':['Forest','Les'],'ly.water':['Streams and water','Potoky a voda'],'ly.roads':['Roads and paths','Silnice a cesty'],'ly.rail':['Railway','Železnice'],'ly.power':['Power line','Elektrické vedení'],'ly.poi':['Amenities','Vybavenost'],'ly.bus':['Bus stops','Zastávky'],'ly.comps':['Asking prices','Nabídkové ceny'],'ly.rings':['Distance rings','Kruhy vzdálenosti'],'ly.mining':['Mining-area hatch','Šrafa poddolovaného území'],
'role.house':['house plot','pozemek domu'],'role.garden':['garden','zahrada'],'role.own-other':['own land (other)','vlastní pozemek (jiný)'],'role.own-water':['own stream bed','vlastní koryto'],'role.stream':['other stream parcel','jiná parcela potoka'],'role.road':['road parcel','parcela cesty'],'role.forest':['forest','les'],'role.neighbour':['neighbour parcel','sousední parcela'],'role.other':['parcel','parcela'],'role.building':['house (building)','dům (budova)'],
'own.own':['own land','vlastní pozemek'],'own.city':['city / municipality','město / obec'],'own.state':['state','stát'],'own.company':['company','společnost'],'own.private':['private person(s)','soukromá osoba'],'own.unknown':['owner not known','vlastník neznámý'],
'leg.roleOwner':['Road parcels by owner:','Parcely cest podle vlastníka:'],'leg.allOwner':['Parcels by owner:','Parcely podle vlastníka:'],'leg.poi':['bus stop / station / shop / school: shape = type','zastávka / nádraží / obchod / škola: tvar = druh'],'leg.read':['read comparable (asking)','prostudovaná srovnatelná nabídka'],'leg.other':['other asking price','další nabídková cena'],'leg.vehicle':['route {id} (vehicle track, {m} m)','trasa {id} (cesta pro vozidla, {m} m)'],'leg.foot':['route {id} (footpath, {m} m)','trasa {id} (pěšina, {m} m)'],
'rt.label':['Route {id}: {m} m to {to}','Trasa {id}: {m} m k {to}'],'rt.short':['{id} · {m} m','{id} · {m} m'],'pylon':['{d} m to pylon','{d} m k stožáru'],
'info.straight':['straight line from the house','vzdušnou čarou od domu'],'info.rparcel':['On an access route.','Na příjezdové trase.'],'info.tower':['Lattice pylon','Příhradový stožár'],'info.towerD':['{d} m from the house.','{d} m od domu.'],'info.house':['House','Dům'],
'poi.bus_stop':['Bus stop','Zastávka'],'poi.playground':['Playground','Hřiště'],'poi.trail':['Trail','Stezka'],'poi.supermarket':['Supermarket','Supermarket'],'poi.school':['School','Škola'],'poi.shop':['Shop','Obchod'],'poi.post':['Post office','Pošta'],'poi.kindergarten':['Kindergarten','Mateřská škola'],'poi.rail':['Railway','Železnice'],'poi.pharmacy':['Pharmacy','Lékárna'],'poi.doctors':['Doctors','Lékaři'],'poi.hospital':['Hospital','Nemocnice'],'poi.nature':['Nature','Příroda'],'poi.viewpoint':['Viewpoint','Vyhlídka'],
'poi.m':['m','m']
};
var u=function(k,rep){var e=UI[k];var s=e?(lang==='cs'?e[1]:e[0]):k;if(rep)for(var r in rep)s=s.split('{'+r+'}').join(rep[r]);return s};
var uo=function(k){return {en:u2(k,0),cs:u2(k,1)}};
var u2=function(k,i){var e=UI[k];return e?e[i]:k};

/* ---------- rich text ---------- */
var TAGS={VERIFIED:['VERIFIED','OVĚŘENO','c-ver'],LIKELY:['LIKELY','PRAVDĚPODOBNĚ','c-lik'],UNVERIFIED:['UNVERIFIED','NEOVĚŘENO','c-unv'],CLAIM:['CLAIM','TVRZENÍ','c-clm'],OBSERVED:['OBSERVED','POZOROVÁNO','c-ver'],ESTIMATE:['ESTIMATE','ODHAD','c-unv']};
var chip=function(k){var t=TAGS[k];return t?'<span class="chip '+t[2]+'">'+esc(lang==='cs'?t[1]:t[0])+'</span>':''};
var rich=function(o){return esc(tx(o)).replace(/\*\*(.+?)\*\*/g,'<b>$1</b>').replace(/\{(VERIFIED|LIKELY|UNVERIFIED|CLAIM|OBSERVED|ESTIMATE)\}/g,function(m,k){return chip(k)})};
var safeUrl=function(s){return /^https?:\/\//i.test(String(s))?String(s):'#'};
var na=function(){return '<p class="na">'+esc(u('na'))+'</p>'};
var cellHtml=function(c,b){var h=(isObj(c))?rich(c):esc(c==null?'':c);return b?'<b>'+h+'</b>':h};
function table(cols,rows,cls){
  var h='<thead><tr>'+cols.map(function(c){return '<th class="'+(c.n?'n':'')+'">'+esc(tx(c.h))+'</th>'}).join('')+'</tr></thead>';
  var b='<tbody>'+rows.map(function(r){return '<tr>'+r.map(function(c,i){var cc=cols[i]||{};return '<td class="'+(cc.n?'n':'')+'" data-l="'+esc(tx(cc.h))+'">'+(c&&c.__html!==undefined?c.__html:cellHtml(c,cc.b))+'</td>'}).join('')+'</tr>'}).join('')+'</tbody>';
  return '<div class="tw"><table class="stack'+(cls?' '+cls:'')+'">'+h+b+'</table></div>';
}
var H=function(k,o){return Object.assign({h:uo(k)},o||{})};
var li=function(it){return isObj(it)&&it.t&&it.x?'<li><b>'+rich(it.t)+'</b> '+rich(it.x)+'</li>':'<li>'+rich(it)+'</li>'};
function blockHtml(b){
  if(!b)return '';var h=b.h?'<h3>'+esc(tx(b.h))+'</h3>':'';
  (b.parts||[]).forEach(function(p){
    if(p.p)h+='<p>'+rich(p.p)+'</p>';else if(p.sm)h+='<p class="sm">'+rich(p.sm)+'</p>';else if(p.an)h+='<p class="an assess" data-lbl="'+esc(u('asLbl'))+'">'+rich(p.an)+'</p>';
    else if(p.ul)h+='<ul>'+p.ul.map(li).join('')+'</ul>';else if(p.ol)h+='<ol>'+p.ol.map(li).join('')+'</ol>';
    else if(p.table)h+=table(p.table.cols,p.table.rows);
    else if(p.box)h+='<div class="box sm"><b>'+esc(tx(p.box.title))+'</b><br>'+rich(p.box.text)+'</div>';
  });
  return h;
}
var columns=function(cols){return cols&&cols.length?'<div class="cols">'+cols.map(function(c){return '<div>'+(c||[]).map(blockHtml).join('')+'</div>'}).join('')+'</div>':''};
var set=function(id,h){var e=$(id);if(e)e.innerHTML=h};
var section=function(id,h){set(id,h&&h.replace(/\s/g,'')?h:na())};

/* ---------- derived data ---------- */
var MD=DATA.map||null,ACC=DATA.access||null,COMPS=DATA.comps||null,REG=DATA.registry||null,CAD=DATA.cadastre||null;
var LEG=N.legal||{};
var regParcels=(REG&&REG.parcels)||{};
var ownerOf=function(n){var p=regParcels[n];return p&&p.owner_type?p.owner_type:null};
var ownLabel=function(n){var p=regParcels[n];if(!p)return u('own.unknown');var t=p.owner_type||'unknown';var s=u('own.'+t);if(p.owner_entity&&(t==='city'||t==='state'||t==='company'))s+=' · '+p.owner_entity;return s};
var cadParcels=(function(){var o={};var c=CAD&&CAD.parcels;if(Array.isArray(c))c.forEach(function(p){o[p.parcel||p.n]=p});else if(isObj(c))o=c;return o})();
function parcelRow(n){
  var nar=(LEG.parcels||[]).filter(function(p){return p.n===n})[0]||{};var reg=regParcels[n]||cadParcels[n]||{};var f=null;
  if(MD)MD.plot.features.forEach(function(x){if(x.k==='parcel'&&x.n===n)f=x});
  var druh=nar.druh||[reg.druh,reg.vyuziti].filter(Boolean).join(', ');
  return {n:n,role:nar.role||null,lv:reg.lv!=null?reg.lv:'',area:reg.area_m2!=null?reg.area_m2:(f?f.a:''),druh:druh,note:nar.note||null,f:f};
}
var parcelOrder=(LEG.parcels||[]).map(function(p){return p.n});

/* ---------- text sections ---------- */
function renderText(){
  safe('hero',function(){
    var hd=N.header||{};
    $('h1').textContent=META.title||'';$('brand').textContent=META.brand||META.title||'';
    $('finding').innerHTML=hd.finding?rich(hd.finding):'';$('hmeta').innerHTML=hd.meta?rich(hd.meta):'';
    var kf=hd.keyFigures||[];
    $('figs').innerHTML=kf.length?kf.map(function(f){return '<div class="fig'+(f.flag?' red':'')+'"><b>'+rich(f.value)+'</b><span>'+rich(f.label)+'</span></div>'}).join(''):na();
  });
  safe('claims',function(){var c=N.claims;var rows=(c&&c.rows)||[];
    section('b-claims',rows.length?'<p>'+rich(c.intro||uo('claims.intro'))+'</p>'+table([H('th.topic',{b:1}),H('th.listing'),H('th.record'),H('th.status')],rows.map(function(r){return [{__html:rich(r.topic)},{__html:rich(r.listing)+' '+chip('CLAIM')},{__html:rich(r.record)+' '+chip(r.conf)},{__html:'<span class="chip '+({matches:'c-mat',contradicts:'c-red'}[r.status]||'c-unv')+'">'+esc(u('st.'+r.status))+'</span>'}]}).map(function(r,i){r[0].__html='<b>'+r[0].__html+'</b>';return r})):'');});
  safe('flags',function(){var f=(N.flags&&N.flags.items)||[];section('b-flags',f.length?'<ol class="flags">'+f.map(function(x){return '<li><b>'+rich(x.title)+'</b> '+chip(x.conf)+'<br>'+rich(x.text)+'</li>'}).join('')+'</ol>':'')});
  safe('risks',function(){var c=N.risks;var rows=(c&&c.rows)||[];
    section('b-risks',rows.length?'<p>'+rich(c.intro||uo('risks.intro'))+'</p>'+table([H('th.risk',{b:1}),H('th.level'),H('th.evidence'),H('th.source'),H('th.conf')],rows.map(function(r){return [r.risk,{__html:'<span class="chip c-'+({'high':'high','medium-high':'medh','medium':'med','low-medium':'low','low':'low','unknown':'unk'}[r.level]||'unk')+'">'+esc(u('lv.'+r.level))+'</span>'},r.evidence,srcText(r),{__html:chip(r.conf)}]})):'')});
  safe('legal',renderLegal);
  safe('energy',renderEnergy);
  safe('market',renderMarket);
  safe('hood',function(){var h=N.hood;section('b-hood',h&&h.columns?columns(h.columns):'')});
  safe('ckintro',function(){var c=N.checklist||{};$('ck-intro').innerHTML=rich(c.intro||uo('ck.intro'))});
  safe('questions',function(){var q=(R.questions||[]);section('b-questions',q.length?'<ol>'+q.map(function(x){return '<li>'+rich(x)+'</li>'}).join('')+'</ol>':'')});
  safe('assessment',function(){var a=N.assessment;if(!a){section('b-assessment','');return}
    var left=(a.risks&&a.risks.length?'<h3>'+esc(u('assess.risks'))+'</h3><ol>'+a.risks.map(function(x){return '<li>'+rich(x)+'</li>'}).join('')+'</ol>':'')+(a.conditions&&a.conditions.length?'<h3>'+esc(u('assess.conds'))+'</h3><ol>'+a.conditions.map(function(x){return '<li>'+rich(x)+'</li>'}).join('')+'</ol>':'');
    var right=a.negotiation&&a.negotiation.length?'<h3>'+esc(u('assess.neg'))+'</h3>'+table([H('th.point',{b:1}),H('th.evid')],a.negotiation.map(function(r){return [r.point,r.evidence]})):'';
    section('b-assessment','<p>'+rich(a.intro||uo('assess.intro'))+'</p><div class="cols"><div>'+left+'</div><div>'+right+'</div></div>')});
  safe('sources',renderSources);
  safe('footer',function(){var d=D.generated||'';var f=N.footer||uo('footer.default');var txt=isObj(f)?rich({en:String(f.en).split('{d}').join(META.asOf||d),cs:String(f.cs).split('{d}').join(META.asOf||d)}):esc(f);
    $('footer').innerHTML='<span>'+txt+'</span><br><span class="tpl">'+esc(u('footer.tpl',{d:d}))+'</span>'});
}
function srcText(r){if(r.source)return esc(r.source);var s=(N.sources&&N.sources.groups)||[];var out=[];(r.src||[]).forEach(function(id){s.forEach(function(g){(g.items||[]).forEach(function(i){if(i.id===id)out.push(i.short||i.url)})})});return esc(out.join('; '))}
function renderLegal(){
  var h='';var rows=LEG.parcels||[];var totals=LEG.parcelTotals||[];
  if(rows.length){
    var trs=rows.map(function(p){var r=parcelRow(p.n);return [{__html:'<b>'+esc(p.n)+'</b>'},r.role,String(r.lv),r.area===''?'':fmt(r.area),r.druh,r.note||'']});
    totals.forEach(function(t){var sum=0,cnt=0;rows.forEach(function(p){var r=parcelRow(p.n);if(String(r.lv)===String(t.lv)&&r.area!==''){sum+=r.area;cnt++}});trs.push([{__html:'<b>LV '+esc(t.lv)+'</b>'},'',String(t.lv),fmt(sum),u('legal.parcelsCount',{n:cnt}),t.note||''])});
    h+='<h3>'+esc(tx(LEG.parcelsTitle||uo('legal.parcelsTitle')))+'</h3>'+table([H('th.parcel'),H('th.role'),H('th.lv'),H('th.m2',{n:1}),H('th.druh'),H('th.note')],trs);
    if(LEG.parcelsNote)h+='<p>'+rich(LEG.parcelsNote)+'</p>';
  }
  var rg=LEG.registry;
  if(REG&&rg&&rg.items&&rg.items.length)h+='<div class="box" id="registry"><b>'+esc(tx(rg.title||uo('reg.title')))+'</b> '+chip(rg.conf||'VERIFIED')+'<ul class="sm">'+rg.items.map(li).join('')+'</ul></div>';
  else h+='<div class="box pend" id="registry-pending"><b>'+esc(tx((rg&&rg.pendingTitle)||uo('reg.pendingTitle')))+'</b><p class="sm">'+rich((rg&&rg.pendingText)||uo('reg.pendingText'))+'</p></div>';
  h+=columns(LEG.columns);
  section('b-legal',h);
}
function renderEnergy(){
  var E=N.energy||{};var top='';
  var ph=E.photos;
  var left=ph&&ph.items&&ph.items.length?'<h3>'+esc(tx(ph.title||uo('energy.photosTitle')))+'</h3>'+(ph.intro?'<p class="sm">'+rich(ph.intro)+'</p>':'')+'<ul>'+ph.items.map(function(x){return '<li>'+rich(x.text)+' '+chip(x.conf)+'</li>'}).join('')+'</ul>':'';
  top=(left||E.penb)?columns([[],[]]).replace('<div></div><div></div>','<div>'+left+'</div><div>'+blockHtml(E.penb)+'</div>'):'';
  set('b-energy-top',top||na());
  var cal=E.calculator||{};
  set('calc-note',cal.note?'<p class="sm">'+rich(cal.note)+'</p>':'');
  set('calc-assump',cal.assumptions?'<div class="box sm"><b>'+esc(u('energy.assump'))+'</b><br>'+rich(cal.assumptions)+'</div>':'');
  var rn=E.renovation;
  set('b-energy-bottom',rn&&rn.table&&rn.table.rows&&rn.table.rows.length?'<h3>'+esc(u('energy.renoTitle'))+'</h3>'+table(rn.table.cols,rn.table.rows)+(rn.note?'<p class="sm">'+rich(rn.note)+'</p>':''):'');
}
function listingById(id){var r=null;((COMPS&&COMPS.listings)||[]).forEach(function(l){if(String(l.id)===String(id))r=l});return r}
function renderMarket(){
  var M=N.market||{};
  set('chartnote',M.chartNote?'<p class="sm">'+rich(M.chartNote)+'</p>':'');
  set('b-market-right',M.compare?blockHtml(M.compare):'');
  var h='';var rc=M.readComparables||[];
  if(rc.length){h+='<h3>'+esc(tx(M.readTitle||uo('market.read')))+'</h3>'+table([H('th.loc',{b:1}),H('th.askprice',{n:1}),H('th.usable',{n:1}),H('th.plot',{n:1}),H('th.ppm',{n:1}),H('th.shows')],rc.map(function(r){var l=listingById(r.id)||{};var url=l.url||r.url;
    var nm=r.name?rich(r.name):esc(l.locality||'');var pr=r.price!=null?r.price:(l.price_czk!=null?fmt(l.price_czk):'');var ar=r.area!=null?r.area:(l.area_m2!=null?l.area_m2:'');var pl=r.plot!=null?r.plot:(l.plot_m2!=null?l.plot_m2:'');var pp=r.ppm!=null?r.ppm:(l.czk_m2!=null?fmt(l.czk_m2):'');
    return [{__html:'<b>'+nm+'</b>'+(url?'<br><a href="'+esc(safeUrl(url))+'" target="_blank" rel="noopener">'+esc(r.linkLabel||'Sreality')+'</a>':'')},String(pr),String(ar),String(pl),String(pp),r.text||'']}))}
  if(M.context&&M.context.length)h+='<h3>'+esc(tx(M.contextTitle||uo('market.context')))+'</h3><ul>'+M.context.map(function(x){return '<li>'+rich(x)+'</li>'}).join('')+'</ul>';
  if(M.an)h+='<p class="an assess" data-lbl="'+esc(u('asLbl'))+'">'+rich(M.an)+'</p>';
  set('b-market-bottom',h);
}
function renderSources(){
  var S=N.sources;if(!S){section('b-sources','');return}
  var h=(S.method?'<p>'+rich(S.method)+'</p>':'');
  h+=(S.groups||[]).map(function(g){return '<h3>'+esc(tx(g.title))+'</h3><ul>'+(g.items||[]).map(function(s){return '<li id="src-'+esc(s.id)+'">'+chip(s.conf)+' <a class="ob" href="'+esc(safeUrl(s.url))+'" target="_blank" rel="noopener">'+esc(s.url)+'</a>'+(s.note?' · '+rich(s.note):'')+'</li>'}).join('')+'</ul>'}).join('');
  if(S.gaps&&S.gaps.length)h+='<h3>'+esc(u('src.gaps'))+'</h3><ul>'+S.gaps.map(function(x){return '<li>'+rich(x)+'</li>'}).join('')+'</ul>';
  section('b-sources',h);
}

/* ---------- calculator ---------- */
var C=R.calculator&&R.calculator.areaM2?R.calculator:null;
function calcInit(){
  var wrap=$('calcwrap');if(!wrap)return;
  if(!C){wrap.innerHTML=na();return}
  var set1=function(id,o,step){var e=$(id);e.min=o.min;e.max=o.max;e.step=o.step||step;e.value=o.default};
  set1('in-n',C.household,1);set1('in-scop',C.scop);set1('in-price',C.price);set1('in-fixed',C.fixedMonthly);set1('in-pv',{min:0,max:C.pv.max,step:C.pv.step,default:C.pv.default});
  $('in-q').innerHTML=C.heatDemand.values.map(function(v){return '<option value="'+v+'"'+(v===C.heatDemand.default?' selected':'')+'>'+v+' kWh/m²·yr</option>'}).join('');
  $('in-dhw').value=C.hotWater.default||'boiler';
  ['in-n','in-q','in-scop','in-price','in-fixed','in-dhw','in-pv'].forEach(function(id){var e=$(id);e.addEventListener('input',function(){safe('calc',calc)});e.addEventListener('change',function(){safe('calc',calc)})});
}
function calc(){
  if(!C)return;
  var n=+$('in-n').value,q=+$('in-q').value,scop=+$('in-scop').value,price=Math.max(0,+$('in-price').value||0),fixedM=Math.max(0,+$('in-fixed').value||0),dhw=$('in-dhw').value,pv=+$('in-pv').value;
  $('o-n').textContent=n;$('o-scop').textContent=scop.toFixed(2);$('o-pv').textContent=pv;
  var uf=C.useFactor;var use=uf[n]!==undefined?uf[n]:uf['default'];
  var area=C.areaM2*(C.heatedShare||1);
  var heatK=q*area*use/scop;
  var hw=C.hotWater;var dhwBoiler=hw.kwhPerPerson*n+hw.standingKwh;
  var dhwK=dhw==='hp'?dhwBoiler/hw.hpCop:dhwBoiler;
  var appK=C.appliancesKwh[n]!==undefined?C.appliancesKwh[n]:C.appliancesKwh[Object.keys(C.appliancesKwh).pop()];
  var elK=heatK+dhwK+appK;
  var cH=heatK*price,cD=dhwK*price,cA=appK*price,cF=fixedM*12;
  var P=C.pv;var pvK=pv*P.yieldKwhPerKwp,pvS=pvK*(P.selfUse*price+(1-P.selfUse)*P.exportCzkPerKwh);
  var yr=cH+cD+cA+cF-pvS,mo=yr/12;
  $('r-m').textContent=fmt(mo);$('r-y').textContent=fmt(yr);
  var rows=[[u('calc.heating'),cH/12,0],[u('calc.hotwater'),cD/12,0],[u('calc.appl'),cA/12,0],[u('calc.fixedc'),cF/12,0]];
  if(pv>0)rows.push([u('calc.pvsave'),-pvS/12,1]);
  var mx=Math.max.apply(null,[1].concat(rows.map(function(r){return Math.abs(r[1])})));
  $('r-bars').innerHTML=rows.map(function(r){return '<div class="bar-row"><span>'+esc(r[0])+'</span><span class="tr"><i class="'+(r[2]?'neg':'')+'" style="width:'+(Math.abs(r[1])/mx*100).toFixed(1)+'%"></i></span><span class="v">'+(r[1]<0?'−':'')+fmt(Math.abs(r[1]))+' '+esc(u('calc.czkmo'))+'</span></div>'}).join('');
  var top=C.scaleMaxCzkMonth||5000,pm=Math.min(100,Math.max(0,mo/top*100));
  var sc='<span class="end" style="left:0">0</span><span class="end" style="right:0">'+fmt(top)+'</span><div class="mk'+(pm>45?' r':'')+'" style="left:'+pm+'%"><span>'+esc(u('calc.model'))+' '+fmt(mo)+'</span></div>';
  if(C.claimCzkMonth){var pc=C.claimCzkMonth/top*100;sc+='<div class="mk claim'+(pc>45?' r':'')+'" style="left:'+pc+'%"><span>'+esc(tx(C.claimLabel)||u('calc.claim'))+' '+fmt(C.claimCzkMonth)+'</span></div>'}
  $('r-scale').innerHTML=sc;
  var f=fmt;
  $('r-sum').innerHTML=esc(u('calc.heating'))+': '+q+' kWh/m² × '+area+' m² × '+use.toFixed(2)+' ÷ '+scop.toFixed(2)+' = <b>'+f(heatK)+' kWh</b><br>'+
   esc(u('calc.hotwater'))+': ('+hw.kwhPerPerson+' × '+n+' + '+hw.standingKwh+')'+(dhw==='hp'?' ÷ '+hw.hpCop.toFixed(1):'')+' = <b>'+f(dhwK)+' kWh</b><br>'+
   esc(u('calc.appl'))+': <b>'+f(appK)+' kWh</b><br>'+
   esc(u('calc.elec'))+': '+f(elK)+' kWh × '+price.toFixed(2)+' = <b>'+f(elK*price)+' CZK</b><br>'+
   esc(u('calc.fixedS'))+': '+f(fixedM)+' × 12 = <b>'+f(cF)+' CZK</b><br>'+
   (pv>0?esc(u('calc.pvS'))+': '+pv+' kWp × '+P.yieldKwhPerKwp+' × ('+P.selfUse+' × '+price.toFixed(2)+' + '+(1-P.selfUse).toFixed(2)+' × '+P.exportCzkPerKwh+') = <b>−'+f(pvS)+' CZK</b><br>':'')+
   esc(u('calc.total'))+': '+f(elK*price)+' + '+f(cF)+(pv>0?' − '+f(pvS):'')+' = <b>'+f(yr)+' CZK/'+esc(u('calc.year'))+'</b> = <b>'+f(mo)+' CZK/'+esc(u('calc.month'))+'</b>';
}

/* ---------- map ---------- */
var M={view:'plot',cx:0,cy:0,z:1,sel:null,col:'role',on:{parcels:1,routes:1,buildings:1,roads:1,rail:1,water:1,forest:1,land:1,power:1,poi:1,bus:1,comps:1,rings:1,mining:1},W:0,H:0};
var VIEW={plot:{ext:250,fit:75,zmin:.3,zmax:9},hood:{ext:2000,fit:2100,zmin:.85,zmax:16}};
var NM=N.map||{};
var HASREG=!!(REG&&REG.parcels&&Object.keys(regParcels).length);
var ROUTES=(ACC&&ACC.routes||[]).filter(function(r){return r.xy&&r.xy.length>1}).slice().sort(function(a,b){return (b.vehicle?1:0)-(a.vehicle?1:0)});
var LAYERS=[['parcels','plot'],['routes',''],['buildings','plot'],['land',''],['forest',''],['water',''],['roads',''],['rail','hood'],['power','plot'],['poi',''],['bus',''],['comps','hood'],['rings','hood'],['mining','']];
var SHAPE={bus_stop:'c',rail:'sq',supermarket:'sq',shop:'sq',post:'sq',school:'tri',kindergarten:'tri',pharmacy:'plus',doctors:'plus',hospital:'plus',playground:'dia',trail:'dia',nature:'dia',viewpoint:'dia'};
var ROAD_M={residential:5,service:3.5,living_street:4,track:2.5,path:1,footway:1,steps:1.5,trunk:9,primary:8,secondary:7,secondary_link:5,tertiary:6};
var HW={trunk:3.6,primary:3,secondary:2.4,secondary_link:1.6,tertiary:1.3};
var ROLEALIAS={'own-track':'own-other','own-streambed':'own-water'};
var KNOWNROLE={house:1,garden:1,'own-other':1,'own-water':1,stream:1,road:1,forest:1,neighbour:1};
var roleOf=function(c){c=ROLEALIAS[c]||c||'other';if(/^road-/.test(c))c='road';return KNOWNROLE[c]?c:'other'};
var LAT0=0,LON0=0,KX=1,KY=110574,MC=[],houseB=-1,towerNearest=null,RPAR=[],SUBJ=null;
var mapReady=false;
function prepMap(){
  if(!MD)return;
  ['plot','hood'].forEach(function(v){((MD[v]||{}).features||[]).forEach(function(f){if(f.p&&f.p.length&&Array.isArray(f.p[0][0]))f.p=f.p[0]})});
  LAT0=MD.origin.lat;LON0=MD.origin.lon;KX=111320*Math.cos(LAT0*Math.PI/180);
  var subjId=COMPS&&COMPS.subject?COMPS.subject.id:null;
  var readIds=((N.market||{}).readComparables||[]).map(function(r){return String(r.id)});
  ((COMPS&&COMPS.listings)||[]).forEach(function(l){
    var isSubj=(subjId&&String(l.id)===String(subjId))||(!subjId&&COMPS.subject&&l.area_m2===COMPS.subject.area_m2&&l.price_czk===COMPS.subject.price_czk);
    if(isSubj||l.lat==null||l.lon==null)return;
    MC.push({x:(l.lon-LON0)*KX,y:(l.lat-LAT0)*KY,name:l.locality||l.title||'',lab:(l.price_czk/1e6).toFixed(3).replace(/0+$/,'').replace(/\.$/,'')+'M',price:l.price_czk,area:l.area_m2,read:readIds.indexOf(String(l.id))>=0,url:l.url});
  });
  var bl=MD.plot.features,best=1e9;
  bl.forEach(function(f,i){if(f.k!=='building')return;var sx=0,sy=0;f.p.forEach(function(q){sx+=q[0];sy+=q[1]});var cx=sx/f.p.length,cy=sy/f.p.length;var inside=inPoly(0,0,f.p);var d=inside?-1:Math.hypot(cx,cy);if(d<best){best=d;houseB=i}});
  var bd=1e9;bl.forEach(function(f){if(f.k==='power'&&f.c==='tower'){var d=Math.hypot(f.p[0][0],f.p[0][1]);if(d<bd){bd=d;towerNearest=f}}});
  if(towerNearest)towerNearest.d=Math.round(bd);
  var inPlot={};bl.forEach(function(f){if(f.k==='parcel')inPlot[f.n]=1});
  ((ACC&&ACC.parcels)||[]).forEach(function(p){if(inPlot[p.parcel]||!p.xy||p.xy.length<3)return;var o={n:p.parcel,a:p.area_m2,p:p.xy};if(Array.isArray(o.p[0][0]))o.p=o.p[0];RPAR.push(o)});
  if(!NM.hatch)M.on.mining=0;
}
function inPoly(px,py,p){var c=false;for(var i=0,j=p.length-1;i<p.length;j=i++){var a=p[i],b=p[j];if((a[1]>py)!==(b[1]>py)&&px<(b[0]-a[0])*(py-a[1])/(b[1]-a[1])+a[0])c=!c}return c}
function dSeg(px,py,a,b){var dx=b[0]-a[0],dy=b[1]-a[1],l=dx*dx+dy*dy;var uu=l?((px-a[0])*dx+(py-a[1])*dy)/l:0;uu=Math.max(0,Math.min(1,uu));return Math.hypot(px-a[0]-uu*dx,py-a[1]-uu*dy)}
function labelPt(f){
  if(f._lp)return f._lp;var p=f.p,a=1e9,b=1e9,c=-1e9,d=-1e9;p.forEach(function(q){a=Math.min(a,q[0]);b=Math.min(b,q[1]);c=Math.max(c,q[0]);d=Math.max(d,q[1])});
  var best=-1,bp=[(a+c)/2,(b+d)/2],NN=22;
  for(var i=0;i<=NN;i++)for(var j=0;j<=NN;j++){var x=a+(c-a)*i/NN,y=b+(d-b)*j/NN;if(!inPoly(x,y,p))continue;var m=1e9;for(var k=0;k<p.length;k++)m=Math.min(m,dSeg(x,y,p[k],p[(k+1)%p.length]));if(m>best){best=m;bp=[x,y]}}
  return f._lp=bp;
}
function bb(f){if(f._b)return f._b;var a=1e9,b=1e9,c=-1e9,d=-1e9;for(var i=0;i<f.p.length;i++){var q=f.p[i];if(q[0]<a)a=q[0];if(q[0]>c)c=q[0];if(q[1]<b)b=q[1];if(q[1]>d)d=q[1]}return f._b=[a,b,c,d]}
function fitScale(){var v=VIEW[M.view];return Math.min(M.W,M.H)/(2*v.fit)}
function scaleNow(){return fitScale()*M.z}
function clampView(){var v=VIEW[M.view];M.z=Math.max(v.zmin,Math.min(v.zmax,M.z));M.cx=Math.max(-v.ext,Math.min(v.ext,M.cx));M.cy=Math.max(-v.ext,Math.min(v.ext,M.cy))}
function niceLen(maxM){var a=[1,2,5,10,20,50,100,200,500,1000,2000,5000];var r=a[0];a.forEach(function(x){if(x<=maxM)r=x});return r}
function pcClass(f){
  var t=ownerOf(f.n),r=roleOf(f.c);
  if(HASREG&&t&&(M.col==='owner'||r==='road'))return 'o-'+t;
  return 'r-'+r;
}
function roleText(n,c){var row=parcelRow(n);if(row.role)return tx(row.role);return u('role.'+roleOf(c))}
function drawMap(){
  var box=$('mapbox'),svg=$('mapsvg');if(!box||!svg||!MD)return;
  var W=box.clientWidth,Hh=box.clientHeight;if(!W||!Hh)return;
  M.W=W;M.H=Hh;clampView();
  var s=scaleNow(),cx=M.cx,cy=M.cy,narrow=W<520;
  var X=function(x){return +(W/2+(x-cx)*s).toFixed(1)},Y=function(y){return +(Hh/2-(y-cy)*s).toFixed(1)};
  var vx0=cx-W/2/s-20/s,vx1=cx+W/2/s+20/s,vy0=cy-Hh/2/s-20/s,vy1=cy+Hh/2/s+20/s;
  var vis=function(f){var b=bb(f);return !(b[2]<vx0||b[0]>vx1||b[3]<vy0||b[1]>vy1)};
  var path=function(p,close){var d='';for(var i=0;i<p.length;i++)d+=(i?'L':'M')+X(p[i][0])+','+Y(p[i][1]);return d+(close?'Z':'')};
  var feats=MD[M.view].features,on=M.on,plot=M.view==='plot';
  var placed=[];
  var hit=function(r){return placed.some(function(q){return r[0]<q[2]&&r[2]>q[0]&&r[1]<q[3]&&r[3]>q[1]})};
  var reserve=function(x,y,w,h){placed.push([x-w/2,y-h/2,x+w/2,y+h/2])};
  var OFFS=[[0,0],[0,-18],[0,18],[40,-6],[-40,-6],[44,16],[-44,16],[0,-36],[0,36],[70,-26],[-70,-26],[70,26],[-70,26],[0,-56],[0,56],[100,0],[-100,0]];
  var lbl=function(txt,ax,ay,o){o=o||{};var w=txt.length*(o.b?7.2:6.6)+10,h=18,offs=o.offs||OFFS;for(var i=0;i<offs.length;i++){var d=offs[i];var px=ax+d[0],py=ay+d[1],r=[px-w/2,py-h/2,px+w/2,py+h/2];if(r[0]<4||r[2]>W-4||r[1]<4||r[3]>Hh-4)continue;if(hit(r))continue;placed.push(r);return((d[0]||d[1])?'<line class="m-leader" x1="'+ax+'" y1="'+ay+'" x2="'+px+'" y2="'+py+'"/>':'')+'<text class="m-txt'+(o.b?' b':'')+'" x="'+px+'" y="'+py+'" text-anchor="middle" dominant-baseline="central">'+esc(txt)+'</text>'}return''};
  reserve(W-30,34,50,60);reserve(80,Hh-26,150,40);
  var base='',land='',forest='',water='',roads='',rail='',blds='',power='',parc='',mark='',labs='',rts='',rpp='';
  var roadNames={};
  feats.forEach(function(f,fi){
    if(f.g!=='point'&&!vis(f))return;
    var k=f.k;
    if(k==='forest'&&on.forest)forest+='<path class="f-forest" d="'+path(f.p,1)+'"/>';
    else if((k==='meadow'||k==='farmland'||k==='residential'||k==='industrial'||k==='cemetery'||k==='park'||k==='landuse'||k==='allotments')&&on.land){var c={meadow:'f-meadow',farmland:'f-farm',residential:'f-res',industrial:'f-ind',cemetery:'f-cem',park:'f-park',landuse:'f-park',allotments:'f-park'}[k];land+='<path class="'+c+'" d="'+path(f.p,1)+'"/>'}
    else if(k==='water'&&on.water)water+='<path class="f-water" d="'+path(f.p,1)+'"/>';
    else if(k==='stream'&&on.water){var w=Math.max(1.4,(f.c==='river'?6:2.2)*s);water+='<path class="l-stream" style="stroke-width:'+w.toFixed(1)+'" d="'+path(f.p,0)+'"/>'}
    else if(k==='road'&&on.roads){
      var m=ROAD_M[f.c]||3;var foot=(f.c==='footway'||f.c==='path'||f.c==='steps');var w2=plot?Math.max(foot?1:1.3,m*s):(HW[f.c]||1.3);
      var maj=(f.c==='trunk'||f.c==='primary'||f.c==='secondary');
      roads+='<path class="l-road'+(maj?' maj':'')+'" style="stroke-width:'+Math.min(w2,plot?30:5).toFixed(1)+(foot?';stroke-dasharray:3 2':'')+'" d="'+path(f.p,0)+'"/>';
      if(f.n&&(plot?(f.c==='residential'||f.c==='living_street'||f.c==='service'):maj)){var pl=f.p,len=0;for(var i=1;i<pl.length;i++)len+=Math.hypot(pl[i][0]-pl[i-1][0],pl[i][1]-pl[i-1][1]);if(!roadNames[f.n]||roadNames[f.n].len<len)roadNames[f.n]={len:len,p:pl}}
    }
    else if(k==='rail'&&on.rail){rail+='<path class="l-rail" style="stroke-width:3" d="'+path(f.p,0)+'"/><path class="l-raild" style="stroke-width:1.5;stroke-dasharray:6 6" d="'+path(f.p,0)+'"/>'}
    else if(k==='building'&&on.buildings){blds+='<path class="'+(fi===houseB?'f-house':'f-bld')+'" d="'+path(f.p,1)+'"/>'}
    else if(k==='power'&&on.power&&plot){
      if(f.c==='line')power+='<path class="l-power" d="'+path(f.p,0)+'"/>';
      else if(f.c==='minor_line')power+='<path class="l-pow2" d="'+path(f.p,0)+'"/>';
      else if(f.c==='tower'){var x=X(f.p[0][0]),y=Y(f.p[0][1]);mark+='<g class="hit" data-k="tower" data-id="0"><circle cx="'+x+'" cy="'+y+'" r="13" fill="transparent"/><path d="M'+(x-5)+','+(y+5)+'L'+x+','+(y-6)+'L'+(x+5)+','+(y+5)+'Z M'+(x-5)+','+(y-1)+'L'+(x+5)+','+(y-1)+'" fill="none" style="stroke:var(--ink);stroke-width:1.8"/></g>';reserve(x,y,16,16)}
      else if(f.c==='pole'){var x2=X(f.p[0][0]),y2=Y(f.p[0][1]);power+='<circle cx="'+x2+'" cy="'+y2+'" r="2.6" style="fill:var(--ink)"/>'}
    }
    else if(k==='parcel'&&on.parcels&&plot){
      var sel=M.sel&&M.sel.k==='parcel'&&M.sel.id===f.n;
      parc+='<path class="pc '+pcClass(f)+(sel?' sel':'')+'" data-k="parcel" data-id="'+esc(f.n)+'" d="'+path(f.p,1)+'"><title>'+esc(f.n+' · '+roleText(f.n,f.c)+' · '+f.a+' m²')+'</title></path>';
    }
  });
  if(plot&&on.routes){
    RPAR.forEach(function(r){if(!vis(r))return;var t=ownerOf(r.n)||'unknown';rpp+='<path class="pc o-'+t+'" data-k="rparcel" data-id="'+esc(r.n)+'" d="'+path(r.p,1)+'"><title>'+esc(r.n+' · '+ownLabel(r.n))+'</title></path>'});
    ROUTES.forEach(function(r){var d=path(r.xy,0);rts+='<path class="rt-c" d="'+d+'"/><path class="rt'+(r.vehicle?'':' a')+'" d="'+d+'"/>'});
  }
  if(on.mining&&NM.hatch)base='<defs><pattern id="hatch" width="9" height="9" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><line x1="0" y1="0" x2="0" y2="9" style="stroke:var(--ink);stroke-width:1;opacity:.16"/></pattern></defs><rect width="'+W+'" height="'+Hh+'" fill="url(#hatch)"/>';
  var hx=X(0),hy=Y(0);
  mark+='<g class="hit" data-k="house" data-id="0"><circle cx="'+hx+'" cy="'+hy+'" r="14" fill="transparent"/><circle cx="'+hx+'" cy="'+hy+'" r="'+(plot?5:6)+'" style="fill:var(--ink);stroke:var(--bg);stroke-width:2"/><circle cx="'+hx+'" cy="'+hy+'" r="'+(plot?10:11)+'" style="fill:none;stroke:var(--ink);stroke-width:1.4"/></g>';
  reserve(hx,hy,22,22);
  if(!plot&&on.comps){MC.forEach(function(c,i){var x=X(c.x),y=Y(c.y);if(x<-30||x>W+30||y<-30||y>Hh+30)return;var w=c.lab.length*7.4+10;var sel=M.sel&&M.sel.k==='comp'&&+M.sel.id===i;mark+='<g class="hit cmp'+(c.read?' read':'')+(sel?' sel':'')+'" data-k="comp" data-id="'+i+'"><rect x="'+(x-w/2)+'" y="'+(y-10)+'" width="'+w+'" height="20" rx="3"/><text x="'+x+'" y="'+y+'" text-anchor="middle" dominant-baseline="central">'+esc(c.lab)+'</text><title>'+esc(c.name+' · '+fmt(c.price)+' CZK')+'</title></g>';reserve(x,y,w,22)})}
  if(on.poi||on.bus){(MD.pois||[]).forEach(function(p,i){var bus=p.cat==='bus_stop';if(bus?!on.bus:!on.poi)return;var x=X(p.x),y=Y(p.y);if(x<-12||x>W+12||y<-12||y>Hh+12)return;var sel=M.sel&&M.sel.k==='poi'&&+M.sel.id===i;var sh=SHAPE[p.cat]||'c';var r=bus?(plot?4:2.8):(plot?5.5:4.5);var g,cl='poi'+(sel?' sel':'');
    if(sh==='c')g='<circle class="'+cl+'" cx="'+x+'" cy="'+y+'" r="'+r+'"/>';
    else if(sh==='sq')g='<rect class="'+cl+'" x="'+(x-r)+'" y="'+(y-r)+'" width="'+2*r+'" height="'+2*r+'"/>';
    else if(sh==='tri')g='<path class="'+cl+'" d="M'+x+','+(y-r-1)+'L'+(x+r+1)+','+(y+r)+'L'+(x-r-1)+','+(y+r)+'Z"/>';
    else if(sh==='plus')g='<path class="'+cl+'" d="M'+(x-1.8)+','+(y-r)+'h3.6v'+(r-1.8)+'h'+(r-1.8)+'v3.6h-'+(r-1.8)+'v'+(r-1.8)+'h-3.6v-'+(r-1.8)+'h-'+(r-1.8)+'v-3.6h'+(r-1.8)+'z"/>';
    else g='<path class="'+cl+'" d="M'+x+','+(y-r-1)+'L'+(x+r+1)+','+y+'L'+x+','+(y+r+1)+'L'+(x-r-1)+','+y+'Z"/>';
    mark+='<g class="hit" data-k="poi" data-id="'+i+'"><circle cx="'+x+'" cy="'+y+'" r="11" fill="transparent"/>'+g+'<title>'+esc((p.name||poiCat(p.cat))+' · '+p.dist_m+' m')+'</title></g>';reserve(x,y,r*2+2,r*2+2)})}
  if(plot){
    if(on.parcels){
      var pf=feats.filter(function(f){return f.k==='parcel'}).sort(function(a,b){var ia=parcelOrder.indexOf(a.n),ib=parcelOrder.indexOf(b.n);return (ia<0?99:ia)-(ib<0?99:ib)});
      pf.forEach(function(f){var lp=labelPt(f);var ax=X(lp[0]),ay=Y(lp[1]);if(ax<8||ax>W-8||ay<8||ay>Hh-8)return;labs+=lbl(narrow?f.n:f.n+' · '+f.a+' m²',ax,ay,{b:1})});
    }
    if(on.power&&towerNearest){var tx2=X(towerNearest.p[0][0]),ty2=Y(towerNearest.p[0][1]);labs+='<line class="m-leader" style="stroke-dasharray:4 3" x1="'+hx+'" y1="'+hy+'" x2="'+tx2+'" y2="'+ty2+'"/>'+lbl(u('pylon',{d:towerNearest.d}),(hx+tx2)/2,(hy+ty2)/2,{offs:[[0,-14],[0,14],[0,-30],[0,30]]})}
  }else{
    labs+=lbl(NM.houseLabel||META.brand||'',hx,hy,{b:1,offs:[[0,-24],[0,24],[70,-18],[-70,-18]]});
    (MD.pois||[]).forEach(function(p){if((p.cat==='rail'||p.cat==='hospital')&&on.poi&&p.name){var x=X(p.x),y=Y(p.y);if(x>0&&x<W&&y>0&&y<Hh)labs+=lbl(narrow?'':p.name,x,y,{offs:[[0,-16],[0,16],[60,0],[-60,0]]})}});
  }
  if(on.roads&&(plot?s>2.2:!narrow)){Object.keys(roadNames).forEach(function(n){var r=roadNames[n];if(r.len*s<110)return;var pl=r.p,acc=0,half=r.len/2,pt=pl[0];for(var i=1;i<pl.length;i++){var d=Math.hypot(pl[i][0]-pl[i-1][0],pl[i][1]-pl[i-1][1]);if(acc+d>=half){var uu=(half-acc)/d;pt=[pl[i-1][0]+uu*(pl[i][0]-pl[i-1][0]),pl[i-1][1]+uu*(pl[i][1]-pl[i-1][1])];break}acc+=d}var x=X(pt[0]),y=Y(pt[1]);if(x>10&&x<W-10&&y>10&&y<Hh-10)labs+=lbl(n,x,y,{offs:[[0,0],[0,-14],[0,14]]})})}
  if(M.sel&&M.sel.k==='poi'){var sp=(MD.pois||[])[+M.sel.id];if(sp){var sx=X(sp.x),sy=Y(sp.y);labs+=lbl(sp.name||poiCat(sp.cat),sx,sy,{b:1,offs:[[0,-18],[0,18],[60,0],[-60,0],[0,-36]]})}}
  if(plot&&on.routes){ROUTES.forEach(function(r){var a=null;r.xy.forEach(function(q){var x=X(q[0]),y=Y(q[1]);if(x>40&&x<W-40&&y>40&&y<Hh-40)a=[x,y]});if(!a)return;var sg=r.vehicle?-1:1;labs+=lbl(narrow?u('rt.short',{id:r.id,m:Math.round(r.length_m)}):u('rt.label',{id:r.id,m:Math.round(r.length_m),to:r.to_name||''}),a[0],a[1],{b:1,offs:[[40,sg*22],[-40,sg*22],[70,sg*44],[-70,sg*44],[0,sg*60]]})})}
  var rings='';
  if(!plot&&on.rings){[500,1000,2000].forEach(function(r){var rr=r*s;rings+='<circle class="ring" cx="'+hx+'" cy="'+hy+'" r="'+rr.toFixed(1)+'"/>';var a=-Math.PI/4;var lx=hx+rr*Math.cos(a),ly=hy+rr*Math.sin(a);if(lx>10&&lx<W-10&&ly>10&&ly<Hh-10)labs+=lbl(r>=1000?(r/1000)+' km':r+' m',lx,ly,{offs:[[0,0],[0,-16],[22,0]]})})}
  var L0=niceLen(130/s);var px=L0*s;var sb='<g><path class="sbar" d="M14,'+(Hh-18)+'h'+px.toFixed(1)+'M14,'+(Hh-24)+'v12M'+(14+px).toFixed(1)+','+(Hh-24)+'v12"/><text class="m-txt" x="14" y="'+(Hh-30)+'">'+(L0>=1000?(L0/1000)+' km':L0+' m')+'</text></g>';
  var north='<g transform="translate('+(W-26)+',14)"><path d="M0,0L8,26L0,21L-8,26Z" style="fill:var(--ink)"/><text class="m-txt b" x="0" y="42" text-anchor="middle">N</text></g>';
  svg.innerHTML='<rect class="m-bg" width="'+W+'" height="'+Hh+'"/>'+base+'<g pointer-events="none">'+land+forest+water+roads+rail+rings+'</g><g>'+rpp+parc+'</g><g pointer-events="none">'+blds+power+rts+'</g><g>'+mark+'</g><g pointer-events="none">'+labs+sb+north+'</g>';
}
var poiCat=function(c){return UI['poi.'+c]?u('poi.'+c):String(c||'').replace(/_/g,' ')};
var mapRaf=0;var scheduleMap=function(){if(mapRaf)return;mapRaf=requestAnimationFrame(function(){mapRaf=0;safe('drawMap',drawMap)})};
function layerAvail(k){if(k==='routes')return ROUTES.length>0||RPAR.length>0;if(k==='comps')return MC.length>0;if(k==='mining')return !!NM.hatch;return true}
function setView(v){M.view=v;M.z=1;M.cx=0;M.cy=0;M.on.bus=v==='plot';M.sel=null;$('view-plot').setAttribute('aria-pressed',v==='plot');$('view-hood').setAttribute('aria-pressed',v==='hood');var cs=$('colseg');if(cs)cs.style.display=(HASREG&&v==='plot')?'':'none';buildLayers();buildLegend();buildInfo();scheduleMap()}
function zoomAt(f,sx,sy){var s0=scaleNow();var wx=M.cx+(sx-M.W/2)/s0,wy=M.cy-(sy-M.H/2)/s0;M.z*=f;clampView();var s1=scaleNow();M.cx=wx-(sx-M.W/2)/s1;M.cy=wy+(sy-M.H/2)/s1;clampView();scheduleMap()}
function buildLayers(){
  var el=$('layers');el.innerHTML=LAYERS.filter(function(l){return (!l[1]||l[1]===M.view)&&layerAvail(l[0])}).map(function(l){return '<label id="lbl-'+l[0]+'" class="'+(M.on[l[0]]?'':'off')+'"><input type="checkbox" id="lyr-'+l[0]+'"'+(M.on[l[0]]?' checked':'')+'><span>'+esc(u('ly.'+l[0]))+'</span></label>'}).join('');
  LAYERS.forEach(function(l){var c=$('lyr-'+l[0]);if(c)c.addEventListener('change',function(){M.on[l[0]]=c.checked?1:0;$('lbl-'+l[0]).className=c.checked?'':'off';scheduleMap()})});
}
function buildLegend(){
  var sw=function(st,txt){return '<span><i style="'+st+'"></i>'+esc(txt)+'</span>'};
  var mix=function(c,p){return 'background:color-mix(in srgb,var(--'+c+') '+p+'%,transparent)'};
  var OWNMIX={own:['ink',40],city:['mute',30],state:['blue',22],company:['red',30],private:['ochre',30],unknown:['ochre',14]};
  var h='';
  if(M.view==='plot'){
    var roles={};MD.plot.features.forEach(function(f){if(f.k==='parcel')roles[roleOf(f.c)]=1});
    var RMIX={house:['ink',20],garden:['green',30],'own-other':['ink',40],'own-water':['blue',45],stream:['blue',18],forest:['green',22],neighbour:['mute',8],other:['mute',8]};
    if(M.col==='role'||!HASREG){Object.keys(RMIX).forEach(function(r){if(roles[r]&&(r!=='road'))h+=sw(mix(RMIX[r][0],RMIX[r][1]),u('role.'+r))});if(roles.road&&!HASREG)h+=sw(mix('mute',20),u('role.road'))}
    h+=sw('background:var(--ink);opacity:.85',u('role.building'));
    if(HASREG){var seen={};MD.plot.features.forEach(function(f){if(f.k==='parcel'){var t=ownerOf(f.n);if(t&&(M.col==='owner'||roleOf(f.c)==='road'))seen[t]=1}});RPAR.forEach(function(r){seen[ownerOf(r.n)||'unknown']=1});
      var ks=Object.keys(OWNMIX).filter(function(k){return seen[k]});
      if(ks.length)h+='<b style="font:600 14px var(--font-d)">'+esc(u(M.col==='owner'?'leg.allOwner':'leg.roleOwner'))+'</b>'+ks.map(function(k){return sw(mix(OWNMIX[k][0],OWNMIX[k][1])+(k==='unknown'?';border-style:dashed':''),u('own.'+k))}).join('')}
    ROUTES.forEach(function(r){h+=sw('background:var(--bg);border-top:3px '+(r.vehicle?'solid':'dashed')+' var(--ink);height:0;width:22px',u(r.vehicle?'leg.vehicle':'leg.foot',{id:r.id,m:Math.round(r.length_m)}))});
  }else{
    h+=sw('background:var(--ink)',u('leg.poi'));
    if(MC.length)h+=sw('background:var(--bg);border:2px solid var(--blue)',u('leg.read'))+sw('background:var(--bg)',u('leg.other'));
  }
  if(NM.hatch)h+=sw('background:repeating-linear-gradient(45deg,transparent 0 3px,color-mix(in srgb,var(--ink) 35%,transparent) 3px 4px)',tx(NM.hatch));
  $('maplegend').innerHTML=h;
}
function buildInfo(){
  var el=$('mapinfo'),s=M.sel,h='';
  if(!s){h=esc(u('map.hint'))+(NM.intro?' '+rich(NM.intro):'')}
  else if(s.k==='parcel'){var r=parcelRow(s.id);h='<b>'+esc(s.id)+'</b> · '+esc(r.role?tx(r.role):u('role.'+roleOf(r.f&&r.f.c)))+(r.lv!==''?' · LV '+esc(r.lv):'')+(r.area!==''?' · '+fmt(r.area)+' m²':'')+(r.druh?' · '+esc(tx(r.druh)):'')+(HASREG&&ownerOf(s.id)?' · '+esc(ownLabel(s.id)):'')+(r.note?'<br>'+rich(r.note):'')}
  else if(s.k==='rparcel'){var rr=null;RPAR.forEach(function(x){if(x.n===s.id)rr=x});var rg=regParcels[s.id]||{};h='<b>'+esc(s.id)+'</b>'+(rg.lv?' · LV '+esc(rg.lv):'')+(rr&&rr.a?' · '+fmt(rr.a)+' m²':'')+' · '+esc(ownLabel(s.id))+'<br>'+esc(u('info.rparcel'))}
  else if(s.k==='poi'){var p=MD.pois[+s.id];h='<b>'+esc(p.name||poiCat(p.cat))+'</b> · '+esc(poiCat(p.cat))+' · '+p.dist_m+' m '+esc(u('info.straight'))}
  else if(s.k==='comp'){var c=MC[+s.id];h='<b>'+esc(c.name)+'</b> · '+fmt(c.price)+' CZK · '+c.area+' m² · '+fmt(c.price/c.area)+' CZK/m² · '+esc(u('chart.ask'))+(COMPS&&COMPS.source?', '+esc(COMPS.source):'')+(c.url?' · <a href="'+esc(safeUrl(c.url))+'" target="_blank" rel="noopener">link</a>':'')}
  else if(s.k==='tower'){h='<b>'+esc(u('info.tower'))+'</b> · '+esc(u('info.towerD',{d:towerNearest?towerNearest.d:'?'}))+(NM.towerNote?' '+rich(NM.towerNote):'')}
  else if(s.k==='house'){h=NM.houseInfo?rich(NM.houseInfo):'<b>'+esc(META.brand||u('info.house'))+'</b>'}
  el.innerHTML=h;
}
function selectMap(sel){M.sel=sel;buildInfo();scheduleMap()}
function initMap(){
  var wrap=$('mapwrap');
  if(!MD){wrap.innerHTML=na();return}
  prepMap();
  var svg=$('mapsvg'),box=$('mapbox');
  var plist=parcelOrder.length?parcelOrder:MD.plot.features.filter(function(f){return f.k==='parcel'}).sort(function(a,b){return b.a-a.a}).map(function(f){return f.n});
  var pc=$('parcelchips');pc.innerHTML=plist.map(function(n){return '<button type="button" class="btn" data-pid="'+esc(n)+'">'+esc(n)+'</button>'}).join('');
  if(!plist.length)pc.style.display='none';
  pc.addEventListener('click',function(e){var b=e.target.closest('[data-pid]');if(!b)return;if(M.view!=='plot')setView('plot');selectMap({k:'parcel',id:b.getAttribute('data-pid')})});
  $('view-plot').addEventListener('click',function(){setView('plot')});$('view-hood').addEventListener('click',function(){setView('hood')});
  if(!HASREG)$('colseg').style.display='none';
  $('col-role').addEventListener('click',function(){M.col='role';$('col-role').setAttribute('aria-pressed',true);$('col-owner').setAttribute('aria-pressed',false);buildLegend();scheduleMap()});
  $('col-owner').addEventListener('click',function(){M.col='owner';$('col-role').setAttribute('aria-pressed',false);$('col-owner').setAttribute('aria-pressed',true);buildLegend();scheduleMap()});
  $('zoom-in').addEventListener('click',function(){zoomAt(1.5,M.W/2,M.H/2)});$('zoom-out').addEventListener('click',function(){zoomAt(1/1.5,M.W/2,M.H/2)});
  $('zoom-reset').addEventListener('click',function(){M.z=1;M.cx=0;M.cy=0;scheduleMap()});
  var ptrs=new Map();var moved=false,start=null,pinch0=0;
  var rect=function(){return svg.getBoundingClientRect()};
  var d2=function(){var a=Array.from(ptrs.values());return Math.hypot(a[0].x-a[1].x,a[0].y-a[1].y)||1};
  svg.addEventListener('pointerdown',function(e){ptrs.set(e.pointerId,{x:e.clientX,y:e.clientY});if(ptrs.size===1){moved=false;start={x:e.clientX,y:e.clientY}}if(ptrs.size===2)pinch0=d2()});
  svg.addEventListener('pointermove',function(e){var p=ptrs.get(e.pointerId);if(!p)return;var dx=e.clientX-p.x,dy=e.clientY-p.y;p.x=e.clientX;p.y=e.clientY;
    if(ptrs.size===1){if(!moved&&Math.hypot(e.clientX-start.x,e.clientY-start.y)>5)moved=true;if(moved){var s=scaleNow();M.cx-=dx/s;M.cy+=dy/s;clampView();scheduleMap()}}
    else if(ptrs.size===2){moved=true;var d=d2();var a=Array.from(ptrs.values());var r=rect();zoomAt(d/pinch0,(a[0].x+a[1].x)/2-r.left,(a[0].y+a[1].y)/2-r.top);pinch0=d}});
  var end=function(e){if(!ptrs.has(e.pointerId))return;ptrs.delete(e.pointerId);if(ptrs.size<2)pinch0=0;
    if(e.type==='pointerup'&&!moved&&ptrs.size===0){var el=e.target.closest?e.target.closest('[data-k]'):null;if(el)selectMap({k:el.getAttribute('data-k'),id:el.getAttribute('data-id')});else if(M.sel)selectMap(null)}};
  svg.addEventListener('pointerup',end);svg.addEventListener('pointercancel',end);svg.addEventListener('pointerleave',function(e){if(e.pointerType==='mouse')ptrs.delete(e.pointerId)});
  svg.addEventListener('wheel',function(e){if(!(e.ctrlKey||e.metaKey))return;e.preventDefault();var r=rect();zoomAt(Math.exp(-e.deltaY*0.01),e.clientX-r.left,e.clientY-r.top)},{passive:false});
  var lat=MD.origin.lat,lon=MD.origin.lon;
  var ll='x='+lon.toFixed(7)+'&amp;y='+lat.toFixed(7)+'&amp;z=18';
  mapLinks=ll;
  mapReady=true;buildLayers();buildLegend();buildInfo();
  if(typeof ResizeObserver!=='undefined'){var ro=new ResizeObserver(function(){scheduleMap()});ro.observe(box)}else window.addEventListener('resize',scheduleMap);
  scheduleMap();
}
var mapLinks='';
function mapAttr(){
  if(!MD)return;var lat=MD.origin.lat,lon=MD.origin.lon;
  $('attr').innerHTML=esc(String(MD.attribution||'').replace('CUZK','ČÚZK'))+'.<br><a href="https://mapy.cz/zakladni?'+mapLinks+'" target="_blank" rel="noopener">mapy.cz</a> · <a href="https://mapy.cz/letecka?'+mapLinks+'" target="_blank" rel="noopener">'+esc(u('map.links.aerial'))+'</a> · <a href="https://mapy.geology.cz/" target="_blank" rel="noopener">'+esc(u('map.links.cgs',{lat:lat.toFixed(4),lon:lon.toFixed(4)}))+'</a> · <a href="https://nahlizenidokn.cuzk.gov.cz/" target="_blank" rel="noopener">'+esc(u('map.links.kn'))+'</a>';
}

/* ---------- chart ---------- */
var CH={mode:'ppm',sel:-1};
var CL=[];
function prepChart(){
  var subj=COMPS&&COMPS.subject||null;var readIds=((N.market||{}).readComparables||[]).map(function(r){return String(r.id)});
  CL=((COMPS&&COMPS.listings)||[]).filter(function(l){return l.area_m2>0&&l.price_czk>0}).map(function(l){
    var isS=subj&&((subj.id&&String(l.id)===String(subj.id))||(!subj.id&&l.area_m2===subj.area_m2&&l.price_czk===subj.price_czk));
    return {a:l.area_m2,p:l.price_czk,name:l.locality||l.title||'',kind:isS?'subject':(readIds.indexOf(String(l.id))>=0?'read':'')};
  });
  if(subj&&!CL.some(function(d){return d.kind==='subject'})&&subj.area_m2&&subj.price_czk)CL.push({a:subj.area_m2,p:subj.price_czk,name:META.brand||'',kind:'subject'});
}
function median(a){a=a.slice().sort(function(x,y){return x-y});var n=a.length;return n?(n%2?a[(n-1)/2]:(a[n/2-1]+a[n/2])/2):null}
function drawChart(){
  var box=$('chartbox'),svg=$('chartsvg');if(!box||!svg||!CL.length)return;var W=box.clientWidth,Hh=box.clientHeight;if(!W||!Hh)return;
  svg.setAttribute('viewBox','0 0 '+W+' '+Hh);var narrow=W<520;
  var m={l:narrow?46:60,r:14,t:26,b:42},pw=W-m.l-m.r,ph=Hh-m.t-m.b;
  var ppm=CH.mode==='ppm';
  var amin=Math.min.apply(null,CL.map(function(d){return d.a})),amax=Math.max.apply(null,CL.map(function(d){return d.a})),vmax=Math.max.apply(null,CL.map(function(d){return ppm?d.p/d.a:d.p}));
  var x0=Math.max(0,Math.floor((amin-10)/20)*20),x1=Math.ceil((amax+5)/20)*20;if(x1<=x0)x1=x0+20;
  var ystep=ppm?(vmax>60000?20000:10000):(vmax>8e6?4e6:2e6);var y1=ppm?Math.floor(vmax/10000)*10000+10000:Math.ceil(vmax/ystep)*ystep;
  var X=function(v){return m.l+(v-x0)/(x1-x0)*pw},Y=function(v){return m.t+ph-v/y1*ph};
  var val=function(d){return ppm?d.p/d.a:d.p};
  var st=(COMPS&&COMPS.stats)||{};var mb=st.municipality_band,ob=st.okres_band;var sc=(COMPS&&COMPS.scope)||{};
  var g='';
  var lo=mb&&mb.lo!=null?mb.lo:null,hi=mb&&mb.hi!=null?mb.hi:null;
  if(lo!=null&&hi!=null)g+='<rect x="'+X(Math.max(lo,x0))+'" y="'+m.t+'" width="'+(X(Math.min(hi,x1))-X(Math.max(lo,x0)))+'" height="'+ph+'" style="fill:var(--ink);fill-opacity:.05"/>';
  for(var v=0;v<=y1;v+=ystep)g+='<line class="ax" x1="'+m.l+'" x2="'+(W-m.r)+'" y1="'+Y(v)+'" y2="'+Y(v)+'"/><text class="axt" x="'+(m.l-6)+'" y="'+Y(v)+'" text-anchor="end" dominant-baseline="central">'+(ppm?(v/1000)+' k':(v/1e6)+' M')+'</text>';
  for(var xv=x0;xv<=x1;xv+=40)g+='<line class="ax" x1="'+X(xv)+'" x2="'+X(xv)+'" y1="'+m.t+'" y2="'+(m.t+ph)+'" style="stroke-dasharray:2 4"/><text class="axt" x="'+X(xv)+'" y="'+(m.t+ph+16)+'" text-anchor="middle">'+xv+'</text>';
  g+='<text class="axt" x="'+(m.l+pw/2)+'" y="'+(Hh-6)+'" text-anchor="middle">'+esc(u('chart.area'))+'</text>';
  g+='<text class="axt" x="'+m.l+'" y="14">'+esc(ppm?u('chart.ypm'):u('chart.yp'))+'</text>';
  if(lo!=null&&hi!=null)g+='<text class="axt" x="'+X((Math.max(lo,x0)+Math.min(hi,x1))/2)+'" y="'+(m.t+12)+'" text-anchor="middle">'+lo+'–'+hi+' m²</text>';
  var refs=[];
  if(mb){var pr=mb.median_price;if(pr==null&&lo!=null)pr=median(CL.filter(function(d){return d.a>=lo&&d.a<=hi}).map(function(d){return d.p}));var rv=ppm?mb.median:pr;if(rv!=null)refs.push([rv,u('chart.median',{p:sc.municipality||'',lo:lo,hi:hi}),0])}
  if(ob){var rv2=ppm?ob.median:ob.median_price;if(rv2!=null)refs.push([rv2,u('chart.median',{p:u('chart.okres',{o:sc.okres||''}),lo:ob.lo!=null?ob.lo:lo,hi:ob.hi!=null?ob.hi:hi}),1])}
  var hiIdx=refs.length>1&&refs[0][0]<refs[1][0]?1:0;
  refs.forEach(function(r,i){var y=Y(r[0]);g+='<line class="ref" x1="'+X(Math.max(lo!=null?lo:x0,x0))+'" x2="'+(W-m.r)+'" y1="'+y+'" y2="'+y+'" '+(i?'style="stroke-dasharray:6 4"':'')+'/><text class="axt" x="'+(W-m.r-4)+'" y="'+(y+(i===hiIdx?-8:14))+'" text-anchor="end" style="fill:var(--blue);font-weight:600">'+esc(r[1]+': '+(ppm?fmt(r[0]):(r[0]/1e6).toFixed(2)+' M')+(narrow?'':ppm?' CZK/m²':' CZK'))+'</text>'});
  var dots='',lab='';
  CL.forEach(function(d,i){var cx=X(d.a),cy=Y(val(d));var cls=d.kind==='subject'?'subj':(d.kind==='read'?'read':'');var r=d.kind==='subject'?7:5.5;
    dots+='<g data-i="'+i+'" tabindex="0"><circle cx="'+cx+'" cy="'+cy+'" r="14" fill="transparent"/><circle class="dot '+cls+(CH.sel===i?' sel':'')+'" cx="'+cx+'" cy="'+cy+'" r="'+r+'"/>'+(d.kind==='subject'?'<circle cx="'+cx+'" cy="'+cy+'" r="12" style="fill:none;stroke:var(--ink);stroke-width:1.5"/>':'')+'<title>'+esc(d.name+' · '+d.a+' m² · '+fmt(d.p)+' CZK · '+fmt(d.p/d.a)+' CZK/m²')+'</title></g>';
    if(d.kind==='subject')lab+='<text class="axt" style="font-weight:600;fill:var(--ink);font-family:var(--font-d);font-size:15px" x="'+(cx+16)+'" y="'+(cy+20)+'">'+esc(META.brand||'')+'</text>';
    else if(d.kind==='read'&&!narrow){var nm=d.name.split(',')[0];var left=cx-10-nm.length*6.5>m.l+6;lab+='<text class="axt" x="'+(left?cx-10:cx+10)+'" y="'+(cy-10)+'" text-anchor="'+(left?'end':'start')+'">'+esc(nm)+'</text>'}});
  svg.innerHTML=g+dots+lab;
}
function chartInfo(i){CH.sel=i;var d=CL[i];var subj=COMPS&&COMPS.subject;
  $('chartinfo').textContent=d?d.name+' · '+d.a+' m² · '+fmt(d.p)+' CZK · '+fmt(d.p/d.a)+' CZK/m² · '+u('chart.ask')+(d.kind==='subject'?' · '+u('chart.subject'):d.kind==='read'?' · '+u('chart.read'):''):u('chart.hint')+(subj?' '+u('chart.subjectIs')+': '+subj.area_m2+' m², '+fmt(subj.price_czk)+' CZK, '+fmt(subj.czk_m2||subj.price_czk/subj.area_m2)+' CZK/m².':'');
  drawChart()}
function initChart(){
  var wrap=$('chartwrap');prepChart();
  if(!CL.length){wrap.innerHTML=na();return}
  var svg=$('chartsvg');
  var pick=function(e){var g=e.target.closest?e.target.closest('[data-i]'):null;if(g)chartInfo(+g.getAttribute('data-i'))};
  svg.addEventListener('click',pick);svg.addEventListener('mouseover',pick);svg.addEventListener('focusin',pick);
  $('ch-ppm').addEventListener('click',function(){CH.mode='ppm';$('ch-ppm').setAttribute('aria-pressed',true);$('ch-price').setAttribute('aria-pressed',false);drawChart()});
  $('ch-price').addEventListener('click',function(){CH.mode='price';$('ch-ppm').setAttribute('aria-pressed',false);$('ch-price').setAttribute('aria-pressed',true);drawChart()});
  if(typeof ResizeObserver!=='undefined'){var ro=new ResizeObserver(function(){safe('chart',drawChart)});ro.observe($('chartbox'))}else window.addEventListener('resize',function(){safe('chart',drawChart)});
  chartInfo(-1);
}

/* ---------- checklist and persistence ---------- */
var CK=R.checklist||{groups:[],items:[]};
var LSCK='hd-'+SLUG+'-checklist',LSLANG='hd-lang';
var CKS={done:{},mode:'mem',pending:{},total:(CK.items||[]).length};
var ckIds={};(CK.items||[]).forEach(function(i){ckIds[i.id]=1});
function lsGet(){try{var v=localStorage.getItem(LSCK);return v?JSON.parse(v):null}catch(e){return null}}
function lsSet(){try{localStorage.setItem(LSCK,JSON.stringify(Object.keys(CKS.done).filter(function(k){return CKS.done[k]})));return true}catch(e){return false}}
function ckStatus(){
  var m=CKS.mode;$('ck-status').textContent=m==='db'?u('ck.db'):m==='local'?u('ck.local'):u('ck.mem');
  var n=Object.keys(CKS.done).filter(function(k){return CKS.done[k]}).length;$('ck-count').textContent=n+' '+u('ck.of')+' '+CKS.total+' '+u('ck.done');
}
function renderCk(){
  var items=CK.items||[];
  if(!items.length){$('ckBody').innerHTML=na();$('ckprog').style.display='none';return}
  $('ckBody').innerHTML=(CK.groups||[]).map(function(g){var its=items.filter(function(i){return i.group===g.id});if(!its.length)return '';
    return '<div class="ck-g"><h3>'+esc(tx(g.title))+'</h3>'+its.map(function(i){var d=!!CKS.done[i.id];var cost=tx(i.cost);
      return '<div class="ck-item'+(d?' done':'')+'" id="ci-'+esc(i.id)+'"><input type="checkbox" id="ck-'+esc(i.id)+'" data-id="'+esc(i.id)+'"'+(d?' checked':'')+'><div><label class="w" for="ck-'+esc(i.id)+'">'+esc(tx(i.what))+'</label><div class="y">'+esc(tx(i.why))+'</div>'+(cost?'<div class="c">'+esc(u('ck.cost'))+': '+esc(cost)+(/\d/.test(cost)?' CZK':'')+'</div>':'')+'</div></div>'}).join('')+'</div>'}).join('');
  ckStatus();
}
var dbCol=null;
var dbKey=function(id){return SLUG+'__'+id};
function persist(id,val){
  if(CKS.mode==='db'&&dbCol){
    return Promise.resolve().then(function(){return val?dbCol.doc(dbKey(id)).set({done:true,at:new Date().toISOString()}):dbCol.doc(dbKey(id)).delete()}).catch(function(){CKS.mode='local';CKS.mode=lsSet()?'local':'mem'});
  }
  CKS.mode=lsSet()?'local':'mem';return Promise.resolve();
}
function initCk(){
  var ls=lsGet();if(ls){ls.forEach(function(k){CKS.done[k]=true});CKS.mode='local'}else CKS.mode=(function(){try{localStorage.setItem(LSCK+'-t','1');localStorage.removeItem(LSCK+'-t');return 'local'}catch(e){return 'mem'}})();
  renderCk();
  $('ckBody').addEventListener('change',function(e){var c=e.target;if(!c||!c.getAttribute)return;var id=c.getAttribute('data-id');if(!id)return;
    CKS.done[id]=c.checked;if(!c.checked)delete CKS.done[id];var row=$('ci-'+id);if(row)row.classList.toggle('done',c.checked);
    if(CKS.mode!=='db')CKS.pending[id]=c.checked;
    ckStatus();safe('persist',function(){persist(id,c.checked).then(ckStatus)})});
  if(CKS.total)upgradeDb();
}
function upgradeDb(){
  var get=function(n){try{var c=window.claude;if(!c||typeof c.use!=='function')return Promise.resolve(null);return Promise.resolve(c.use(n)).catch(function(){return null})}catch(e){return Promise.resolve(null)}};
  var user,db;
  return get('user').then(function(x){user=x;return get('db')}).then(function(x){db=x;if(!user||!db)return null;return user.id()}).then(function(id){
    if(!id)return;
    var col=db.collection('data/users/'+id);
    var tmo=new Promise(function(_,rej){setTimeout(function(){rej(new Error('timeout'))},10000)});
    return Promise.race([col.get(),tmo]).then(function(snap){
      var docs=(snap&&snap.docs)?Array.from(snap.docs):[];var remote={};var pre=SLUG+'__';
      docs.forEach(function(d){try{var v=d.data();if(!(v&&v.done))return;var k=d.id;if(k.indexOf(pre)===0){remote[k.slice(pre.length)]=true}else if(CK.legacyDbKeys&&ckIds[k]){remote[k]=true}}catch(e){}});
      var pend=Object.assign({},CKS.pending);CKS.done=remote;dbCol=col;CKS.mode='db';
      var chain=Promise.resolve();
      Object.keys(pend).forEach(function(k){CKS.done[k]=pend[k];if(!pend[k])delete CKS.done[k];chain=chain.then(function(){return pend[k]?col.doc(dbKey(k)).set({done:true,at:new Date().toISOString()}):col.doc(dbKey(k)).delete()}).catch(function(){CKS.mode='local';lsSet()})});
      return chain.then(function(){CKS.pending={};renderCk()});
    });
  }).catch(function(){});
}

/* ---------- language, mode ---------- */
function applyUI(){
  Array.prototype.forEach.call(document.querySelectorAll('[data-ui]'),function(e){e.textContent=u(e.getAttribute('data-ui'))});
  Array.prototype.forEach.call(document.querySelectorAll('[data-ui-aria]'),function(e){e.setAttribute('aria-label',u(e.getAttribute('data-ui-aria')))});
  $('view-plot').textContent=u('map.plot')+' ('+VIEW.plot.ext+' m)';$('view-hood').textContent=u('map.hood')+' ('+(VIEW.hood.ext/1000)+' km)';
  var o=$('opt-boiler');if(o)o.textContent=u('calc.boiler');o=$('opt-hp');if(o)o.textContent=u('calc.hp');
  $('mapsvg').setAttribute('aria-label',u('map.label'));$('chartsvg').setAttribute('aria-label',u('chart.label'));
  var t=document.querySelector('title');if(t)t.textContent=(META.brand||META.title||'')+' dossier';
}
function setLang(l){
  lang=l;var h=document.documentElement;h.setAttribute('data-lang',l);h.setAttribute('lang',l);
  $('lang-en').setAttribute('aria-pressed',l==='en');$('lang-cs').setAttribute('aria-pressed',l==='cs');
  try{localStorage.setItem(LSLANG,l)}catch(e){}
  safe('ui',applyUI);safe('text',renderText);safe('calc',calc);
  safe('map',function(){if(mapReady){buildLayers();buildLegend();buildInfo();mapAttr();scheduleMap()}});
  safe('chart',function(){if(CL.length)chartInfo(CH.sel)});safe('ck',renderCk);
}
function setMode(m){mode=m;document.documentElement.setAttribute('data-mode',m);$('mode-facts').setAttribute('aria-pressed',m==='facts');$('mode-assess').setAttribute('aria-pressed',m==='assess')}

safe('init-lang',function(){var l='en';try{var s=localStorage.getItem(LSLANG);if(s==='cs'||s==='en')l=s}catch(e){}lang=l});
safe('calcinit',calcInit);
safe('mapinit',initMap);
safe('chartinit',initChart);
safe('ckinit',initCk);
safe('switches',function(){
  $('lang-en').addEventListener('click',function(){setLang('en')});$('lang-cs').addEventListener('click',function(){setLang('cs')});
  $('mode-facts').addEventListener('click',function(){setMode('facts')});$('mode-assess').addEventListener('click',function(){setMode('assess')});
  setMode('facts');
});
setLang(lang);
})();
