interface Point {lat:number;lon:number}

// Only the distances survive the calculation. The GPS fix stays on the device.
export function stationDistances(stations:readonly (Point & {code:string})[],fix:Point){
  const rad=Math.PI/180;
  const distances=new Map<string,number>();
  for(const s of stations){
    const h=Math.sin((s.lat-fix.lat)*rad/2)**2+
      Math.cos(fix.lat*rad)*Math.cos(s.lat*rad)*Math.sin((s.lon-fix.lon)*rad/2)**2;
    distances.set(s.code,12742*Math.asin(Math.sqrt(Math.min(1,h))));
  }
  return distances;
}
