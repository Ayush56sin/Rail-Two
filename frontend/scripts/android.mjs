import {existsSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {createRequire} from 'node:module';

const require=createRequire(import.meta.url);
const cli=require.resolve('@capacitor/cli/bin/capacitor');
function cap(action){
  execFileSync(process.execPath,[cli,action,'android'],{stdio:'inherit'});
}

if(!existsSync('android')) cap('add');
cap('sync');
