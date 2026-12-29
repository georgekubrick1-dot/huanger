/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
/** Isolate SVG definition IDs per instance; geometry, fills and strokes remain unchanged. */
export function scopeSvgIds(xml:string,scope:string):string {
  const names=new Map<string,string>();
  for(const match of xml.matchAll(/\bid="([^"]+)"/g)) names.set(match[1],scope+'-'+names.size);
  return xml.replace(/\bid="([^"]+)"/g,(all,id:string)=>'id="'+names.get(id)+'"')
    .replace(/url\(#([^)]+)\)/g,(all,id:string)=>names.has(id)?'url(#'+names.get(id)+')':all)
    .replace(/((?:xlink:)?href)="\#([^"]+)"/g,(all,attr:string,id:string)=>names.has(id)?attr+'="#'+names.get(id)+'"':all);
}
