import {readFileSync} from 'node:fs';

const read=path=>readFileSync(new URL(path,import.meta.url),'utf8');
export const {version}=JSON.parse(read('../src/manifest.json'));
export const readPackage=file=>read('../dist/BitbucketReview-'+version+'/'+file);
