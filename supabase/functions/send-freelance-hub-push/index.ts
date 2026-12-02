import "jsr:@supabase/functions-js/edge-runtime.d.ts";
const enc = new TextEncoder();
function b64url(bytes: Uint8Array) { let s=""; for (const b of bytes) s+=String.fromCharCode(b); return btoa(s).replace(/=/g,"").replace(/\\+/g,"-").replace(/\\//g,"_"); }
function part(value: unknown) { return b64url(enc.encode(JSON.stringify(value))); }
function pemBytes(pem: string) { const raw=atob(pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\\s/g,"")); return Uint8Array.from(raw,c=>c.charCodeAt(0)); }
async function googleToken(sa: Record<string,string>) {
 const now=Math.floor(Date.now()/1000);
 const unsigned=part({alg:"RS256",typ:"JWT"})+"."+part({iss:sa.client_email,scope:"https://www.googleapis.com/auth/firebase.messaging",aud:sa.token_uri||"https://oauth2.googleapis.com/token",iat:now,exp:now+3600});
 const key=await crypto.subtle.importKey("pkcs8",pemBytes(sa.private_key),{name:"RSASSA-PKCS1-v1_5",hash:"SHA-256"},false,["sign"]);
 const sig=new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5",key,enc.encode(unsigned)));
 const res=await fetch(sa.token_uri||"https://oauth2.googleapis.com/token",{method:"POST",headers:{"Content-Type":"application/x-www-form-urlencoded"},body:new URLSearchParams({grant_type:"urn:ietf:params:oauth:grant-type:jwt-bearer",assertion:unsigned+"."+b64url(sig)})});
 const data=await res.json(); if(!res.ok||!data.access_token) throw new Error("Google OAuth token exchange failed"); return data.access_token as string;
}
function fcmErrorCode(raw: string) {
 try { const data=JSON.parse(raw); return String(data.error?.details?.find((x: any)=>x.errorCode)?.errorCode || data.error?.status || "UNKNOWN").slice(0,80); }
 catch { return "UNPARSEABLE_ERROR"; }
}
function fcmErrorCode(raw: string) {
 try { const data=JSON.parse(raw); return String(data.error?.details?.find((x: any)=>x.errorCode)?.errorCode || data.error?.status || "UNKNOWN").slice(0,80); }
 catch { return "UNPARSEABLE_ERROR"; }
}
Deno.serve(async req=>{
 let stage="request";
 if(req.method!=="POST") return new Response("Method not allowed",{status:405});
 const expected=Deno.env.get("FREELANCE_HUB_PUSH_WEBHOOK_SECRET")||"";
 if(!expected||req.headers.get("x-push-webhook-secret")!==expected) return new Response("Unauthorized",{status:401});
 try {
  stage="parse_payload"; const payload=await req.json(); const row=payload.record??payload; const userId=String(row.user_id||"");
  if(!/^[0-9a-f-]{36}$/i.test(userId)) return Response.json({error:"Invalid user id"},{status:400});
  const url=Deno.env.get("SUPABASE_URL")||""; const key=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||""; const saText=Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON")||"";
  if(!url||!key||!saText) return Response.json({error:"Push secrets are not configured"},{status:503});
  stage="parse_service_account"; const sa=JSON.parse(saText);
  if(!sa.client_email||!sa.private_key||!sa.project_id) throw new Error("Firebase service account missing required fields");
  const query=new URL("/rest/v1/device_push_tokens",url);
  query.searchParams.set("select","id,fcm_token"); query.searchParams.set("user_id","eq."+userId); query.searchParams.set("is_active","eq.true");
  stage="lookup_device_tokens"; const list=await fetch(query,{headers:{apikey:key,Authorization:"Bearer "+key}});
  if(!list.ok) throw new Error("Token lookup failed");
  const devices=await list.json() as Array<{id:string;fcm_token:string}>;
  if(!devices.length) return Response.json({sent:0,failed:0,total:0,reason:"no_active_devices"});
  stage="google_oauth"; const access=await googleToken(sa); const title=String(row.title||"Freelance Hub").slice(0,120); const body=String(row.body||"You have a new notification.").slice(0,1000);
  stage="fcm_send";
  const results=await Promise.all(devices.map(async device=>{
   const response=await fetch("https://fcm.googleapis.com/v1/projects/"+encodeURIComponent(sa.project_id)+"/messages:send",{method:"POST",headers:{Authorization:"Bearer "+access,"Content-Type":"application/json"},body:JSON.stringify({message:{token:device.fcm_token,data:{title,body,notification_id:String(row.id||""),screen:String(row.target_type||"notifications"),resource_id:String(row.target_id||"")},android:{priority:"HIGH"}}})});
   if(response.ok) return {ok:true};
   const code=fcmErrorCode(await response.text());
   console.error("fcm_token_rejected",{token_id:device.id,http_status:response.status,error_code:code});
   let deactivated=false;
   if(response.status===404||code==="UNREGISTERED"){
    const cleanup=await fetch(new URL("/rest/v1/device_push_tokens?id=eq."+encodeURIComponent(device.id),url),{method:"PATCH",headers:{apikey:key,Authorization:"Bearer "+key,"Content-Type":"application/json","Prefer":"return=minimal"},body:JSON.stringify({is_active:false})});
    deactivated=cleanup.ok;
    if(!cleanup.ok) console.error("fcm_token_cleanup_failed",{token_id:device.id,http_status:cleanup.status});
   }
   return {ok:false,status:response.status,code,deactivated};
  }));
  const accepted=results.filter(x=>x.ok).length;
  const rejected=results.filter(x=>!x.ok) as Array<{ok:false,status:number,code:string,deactivated:boolean}>;
  const summary={sent:accepted,failed:rejected.length,total:devices.length,failures:rejected.reduce((acc,item)=>{const k=item.code+"_"+item.status;acc[k]=(acc[k]||0)+1;return acc;},{} as Record<string,number>),deactivated:rejected.filter(x=>x.deactivated).length};
  console.info("push_delivery_summary",summary);
  return Response.json(summary);
 } catch (error) { const message=error instanceof Error ? error.message : String(error); console.error("push_delivery_failure", {stage, error:message.slice(0,300)}); return Response.json({error:"Push delivery failed",stage},{status:500}); }
});