import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const source = process.argv[2];
if (!source) throw new Error('Pass the path to the Superlogical SVG catalog');
const target = process.argv[3] ?? fileURLToPath(new URL('../app/src/main/res/drawable-nodpi/', import.meta.url));
const manifest = new URL('../app/src/main/assets/licenses/superlogical-icons.json', import.meta.url);
const { icons } = JSON.parse(readFileSync(manifest, 'utf8'));
mkdirSync(target, { recursive: true });

function srgb(p3) {
    const [r,g,b] = p3.split(' ').map(Number).map(v => v <= .04045 ? v/12.92 : ((v+.055)/1.055)**2.4);
    return '#' + [1.22494*r-.22494*g, -.042057*r+1.042057*g, -.019638*r-.078636*g+1.098274*b]
        .map(v => v <= .0031308 ? 12.92*v : 1.055*v**(1/2.4)-.055)
        .map(v => Math.round(Math.min(1,Math.max(0,v))*255).toString(16).padStart(2,'0')).join('');
}
// Match the light catalog swatches. Some upstream SVGs use a generic blue
// background or a white mask even on a nearly white tile.
const colors = {
  amp:['#dfdfbd','#0e2119'], android:['#00a950'], antigravity:['#fafafa','url(#spectrum)'],
  azure:['#009fea','#c9ecff'], bat:['#34369a'], bazel:['#58d26c'], boundary:['#eb5361'],
  buck:['#e87918'], buildkite:['#00c988'], bun:['#fbf0df','#17120d'],
  caddy:['#072e3d','#05cbb0'], charm:['#8047e9'], clang:['#caf0ff','#032733'],
  cloudflare:['#fa8b22'], coder:['#ffffff','#000000'], copilot:['#fafafa','#8c6af0'],
  crush:['#8f46dc'], cursor:['#faf9ed','#393630'], d2:['#f2f3ff','#4265e9'],
  datadog:['#9100ef'], dbcli:['#201816'], delta:['#f7f4eb','#d94824'],
  depot:['#edf0f5','#0c0c0c'], devin:['#fafafa','#080808'], docker:['#5e70fa','#111111'],
  droid:['#080808'], duckdb:['#ffee00','#171717'], e2b:['#060606','#ee0000'],
  emacs:['#7747a3'], expo:['#fdfdfd','#000000'], flutter:['#5abff3'], fm:['#07cbbf'], fx:['#111111'],
  gemini:['#f9f9f9','url(#spectrum)'], butler:['#b6e6e6','#000000'], gitchanges:['#3cb554'],
  github:['#ffffff','#000000'], gnu:['#ffffff','#000000'], goose:['#ffffff','#000000'], gradle:['#00b9be'],
  hermes:['#fafafa','#1517dc'], hx:['#361e7f','#c2caff'], 'hugging-face':['#ffd31c','#271b05'],
  hunk:['#f5f3eb','#008538'], 'ibm-bob':['#6545fa'], k9s:['#134fea'], kiro:['#9a23ff'],
  'llama-cpp':['#fefefe','#000000'], maki:['#f8dcec','#6b5068'], mastra:['#050505'], meta:['#ffffff','#0089f7'],
  micro:['#312f87'], minimal:['#f7f4ef','#000000'], mise:['#fffcf7','#970440'],
  mistral:['#ff5802'], modal:['#111111','#33bc61'], mole:['#224930'], nano:['#dbd0c3','#655c58'],
  pi:['#ffffff','#000000'],
};

function render(id, raw, work) {
    // The source uses alpha masks. White mask paint also works on luminance-only renderers.
    let input = raw.toString().replace(/base64,([^"]+)/, (_,b64)=>{
        const mask = Buffer.from(b64,'base64').toString()
            .replace(/(fill|stroke|stop-color)="(?!none|url)[^"]+"/g, '$1="#fff"')
            .replace(/<svg [^>]+>/, tag => tag.replace(/ (fill|color)="[^"]*"/g,'').replace('<svg ', '<svg color="white" fill="white" '));
        return 'base64,' + Buffer.from(mask).toString('base64');
    }).replace(/color\(display-p3 ([0-9. ]+)\)/g, (_,p3)=>srgb(p3))
      .replace('viewBox="0 0 73 60"', 'viewBox="6 6 61 48"');
    if (colors[id]) {
        const [bg, fg] = colors[id];
        input = input.replace(/(<rect x="7.23"[^>]*?fill=")[^"]+"/, '$1'+bg+'"');
        if (fg) input = input.replace(/(<g mask="[^"]+"[^>]*><rect [^>]*?fill=")[^"]+"/, '$1'+fg+'"');
        if (fg === 'url(#spectrum)') {
            input = input.replace('<defs>', '<defs><linearGradient id="spectrum" x2=".8" y2=".8"><stop stop-color="#e93844"/><stop offset=".25" stop-color="#f9ba25"/><stop offset=".45" stop-color="#1eb58a"/><stop offset=".7" stop-color="#3f7afa"/><stop offset="1" stop-color="#8d41f0"/></linearGradient>');
        }
    }
    const svg = join(work, 'tile.svg');
    const png = join(work, 'tile.png');
    const output = join(target, 'program_' + id.replaceAll('-', '_') + '.webp');
    const options = { stdio: 'inherit', timeout: 10000 };
    writeFileSync(svg, input);
    execFileSync('rsvg-convert', ['-w', '183', '-h', '144', svg, '-o', png], options);
    execFileSync('magick', [png, '-define', 'webp:lossless=true', output], options);
}

const work = mkdtempSync(join(tmpdir(), 'rexile-icons-'));
try {
    for (const id of icons) {
        const raw = readFileSync(join(source, id + '.svg'));
        render(id, raw, work);
    }
} finally {
    rmSync(work, { recursive: true });
}
