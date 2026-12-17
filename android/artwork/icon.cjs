const sharp=require("sharp")
const elem=(body)=>Buffer.from('<svg width="1024" height="1024" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">'+body+'</svg>')
function grad(id,colors,params='x2="0" y2="1"',kind='linearGradient'){
return '<'+kind+' id="'+id+'" '+params+'>'+colors.split(' ').map((c,i,a)=>'<stop offset="'+i/(a.length-1)+'" stop-color="#'+c+'"/>').join('')+'</'+kind+'>'
}
const path=(d,id,other="")=>'<path d="'+d+'" fill="url(#'+id+')" '+other+'/>'
const back=elem(grad('night','3c80a0 19365f 0b1939 070e25','cx=".5" cy=".36" r=".61"','radialGradient')+
'<rect width="1024" height="1024" fill="url(#night)"/>')
const screen='M166 269 Q166 211 226 225 Q512 289 798 225 Q858 211 858 269 L858 568 Q858 629 800 612 Q512 538 224 612 Q166 629 166 568 Z'
const mid=elem(grad("sky","12749b 37c5cd a5f2d6 ffdb99 ff906e",'x1=".4" x2=".64" y2="1"')+
grad("glass","e5fffa 89ffff 35afb6",'x2=".35" y2="1"')+
grad("ridge","118da1 164478")+grad("peak","4098ad 39568b")+grad("pink","ffab89 e06d76")+
grad("haze","fffaab ffa772","cx='.5' cy='.5' r='.5'","radialGradient")+
'<clipPath id="frame"><path d="'+screen+'"/></clipPath>'+
path(screen,'sky')+'<g clip-path="url(#frame)">'+
'<circle cx="694" cy="515" r="77" fill="#fff8c9"/>'+
path('M120 430 L245 474 Q275 488 300 482 L380 458 L556 534 L716 496 L966 411 V710 H120Z','peak')+
path('M430 562 Q605 507 630 520 L702 533 L784 485 L946 418 V720 H430Z','pink')+
path('M120 411 L233 465 Q275 475 324 502 L446 539 L567 555 L693 548 L860 516 L880 726 H120Z','ridge')+
'<path d="M151 554 Q536 516 879 565 V720 H151Z" fill="#142955"/>'+
'</g><path d="'+screen+'" fill="none" stroke="url(#glass)" stroke-width="11"/>')
const person=(x,id)=>'<g transform="translate('+x+' 16)">'+
path('M-126 738 C-126 619 126 619 126 738 Q126 768 92 768 H-92 Q-126 768 -126 738Z',id,'stroke="#0e1834" stroke-width="19"')+
'<circle cy="611" r="81" fill="#0c1b3c"/><circle cy="611" r="65" fill="url(#'+id+')"/></g>'
const front=elem(grad("mint","e2fff9 83f8e3 21bfc8",'x2=".5" y2="1"')+
grad("coral","ffedba ffad81 f16a70",'x2=".45" y2="1"')+
'<g transform="translate(0 -17)"><path d="M454 357 Q454 322 487 341 L607 412 Q637 430 607 448 L487 519 Q454 538 454 503Z" fill="#133f6d" opacity=".24" transform="translate(0 7)"/><path d="M454 357 Q454 322 487 341 L607 412 Q637 430 607 448 L487 519 Q454 538 454 503Z" fill="#fff"/></g>'+
person(378,'mint')+person(646,'coral'))
;(async()=>{
const layers=await Promise.all([back,mid,front].map(async(b,i)=>{
require('fs').writeFileSync('layer'+i+'.svg',b)
await sharp(b).withIccProfile("p3").png().toFile('layer'+i+'.png')
return {input:b}
}))
const raw=await sharp(back).composite(layers.slice(1)).png().toBuffer()
await sharp(raw).resize(320).composite([{input:Buffer.from('<svg width="320" height="320"><circle cx="160" cy="160" r="160"/></svg>'),blend:"dest-in"}]).png().toFile("preview.png")
})()

