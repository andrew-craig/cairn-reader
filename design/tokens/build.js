// Generates each app's color file from colors.json (the single source of the
// palette). Output files are committed; CI fails if they drift from the source.
import { mkdirSync, rmSync, writeFileSync } from 'node:fs';
import StyleDictionary from 'style-dictionary';

const HEADER = 'Generated from design/tokens/colors.json by `npm run build -w @cairn/tokens`. Do not edit.';
const MODES = ['light', 'dark'];

// { light: { primary: '#…', … }, dark: { … } }, failing if the modes' token names differ.
function byMode(dictionary) {
  const modes = Object.fromEntries(MODES.map((mode) => [mode, {}]));
  for (const token of dictionary.allTokens) {
    const [mode, name] = token.path;
    modes[mode][name] = token.$value;
  }
  const names = MODES.map((mode) => Object.keys(modes[mode]).sort().join());
  if (new Set(names).size !== 1) throw new Error('colors.json: light and dark must define the same tokens');
  return modes;
}

const kebab = (name) => name.replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`);
const cssVars = (colors, indent) =>
  Object.entries(colors)
    .map(([name, value]) => `${indent}--color-${kebab(name)}: ${value};`)
    .join('\n');

StyleDictionary.registerFormat({
  name: 'css/color-schemes',
  format: ({ dictionary }) => {
    const { light, dark } = byMode(dictionary);
    return `/* ${HEADER} */
:root {
${cssVars(light, '  ')}
}

@media (prefers-color-scheme: dark) {
  :root {
${cssVars(dark, '    ')}
  }
}
`;
  },
});

StyleDictionary.registerFormat({
  name: 'typescript/color-schemes',
  format: ({ dictionary }) => `// ${HEADER}
export const Colors = ${JSON.stringify(byMode(dictionary), null, 2).replace(/"(\w+)":/g, '$1:').replace(/"/g, "'")};
`,
});

// '#RRGGBB' or '#RRGGBBAA' to Android's '#[AA]RRGGBB'.
const argb = (hex) => (hex.length === 9 ? `#${hex.slice(7)}${hex.slice(1, 7)}` : hex);
const composeColor = (hex) => `Color(0x${argb(hex).slice(1).padStart(8, 'F')})`;

StyleDictionary.registerFormat({
  name: 'compose/color-schemes',
  format: ({ dictionary }) => {
    const modes = byMode(dictionary);
    const set = (mode) =>
      `val ${mode[0].toUpperCase()}${mode.slice(1)}Colors = CairnColors(
${Object.entries(modes[mode])
  .map(([name, value]) => `    ${name} = ${composeColor(value)},`)
  .join('\n')}
)
`;
    return `// ${HEADER}
package com.cairnapp.cairnreader.app

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
data class CairnColors(
${Object.keys(modes.light)
  .map((name) => `    val ${name}: Color,`)
  .join('\n')}
)

${MODES.map(set).join('\n')}`;
  },
});

// Only the colors that Android's XML needs before Compose draws: window, splash screen and launcher icon.
const XML_TOKENS = ['background', 'brand'];
StyleDictionary.registerFormat({
  name: 'android/xml-colors',
  format: ({ dictionary, file }) => {
    const colors = byMode(dictionary)[file.options.mode];
    return `<?xml version="1.0" encoding="utf-8"?>
<!-- ${HEADER} -->
<resources>
${XML_TOKENS.map((name) => `    <color name="${name}">${argb(colors[name])}</color>`).join('\n')}
</resources>
`;
  },
});

// Xcode's asset-catalog JSON: two-space indent and " : " separators.
const xcodeJSON = (value) => `${JSON.stringify(value, null, 2).replace(/": /g, '" : ')}\n`;
const XCODE_INFO = { author: 'xcode', version: 1 };

// '#RRGGBB' or '#RRGGBBAA' to an sRGB colorset entry.
function colorsetColor(hex) {
  const [red, green, blue] = [1, 3, 5].map((i) => `0x${hex.slice(i, i + 2)}`);
  const alpha = hex.length === 9 ? parseInt(hex.slice(7, 9), 16) / 255 : 1;
  return { 'color-space': 'srgb', components: { alpha: alpha.toFixed(3), blue, green, red } };
}

// One <token>.colorset per token with a light (any) and dark appearance. The catalog is
// wholly generated, so it is recreated each build and removed tokens disappear.
StyleDictionary.registerAction({
  name: 'ios/colorsets',
  do: (dictionary, platform) => {
    const catalog = platform.buildPath;
    rmSync(catalog, { recursive: true, force: true });
    mkdirSync(catalog, { recursive: true });
    writeFileSync(`${catalog}/Contents.json`, xcodeJSON({ info: XCODE_INFO }));
    const { light, dark } = byMode(dictionary);
    for (const name of Object.keys(light)) {
      mkdirSync(`${catalog}/${name}.colorset`);
      writeFileSync(
        `${catalog}/${name}.colorset/Contents.json`,
        xcodeJSON({
          colors: [
            { color: colorsetColor(light[name]), idiom: 'universal' },
            {
              appearances: [{ appearance: 'luminosity', value: 'dark' }],
              color: colorsetColor(dark[name]),
              idiom: 'universal',
            },
          ],
          info: XCODE_INFO,
        }),
      );
    }
  },
  undo: () => {},
});

const sd = new StyleDictionary({
  source: [new URL('./colors.json', import.meta.url).pathname],
  log: { verbosity: 'silent' },
  platforms: {
    web: {
      buildPath: new URL('../../apps/web/src/theme/', import.meta.url).pathname,
      files: [{ destination: 'colors.css', format: 'css/color-schemes' }],
    },
    site: {
      buildPath: new URL('../../apps/site/src/styles/', import.meta.url).pathname,
      files: [{ destination: 'colors.css', format: 'css/color-schemes' }],
    },
    mobile: {
      buildPath: new URL('../../apps/mobile/src/constants/', import.meta.url).pathname,
      files: [{ destination: 'colors.ts', format: 'typescript/color-schemes' }],
    },
    android: {
      buildPath: new URL('../../apps/android/app/src/main/', import.meta.url).pathname,
      files: [
        { destination: 'java/com/cairnapp/cairnreader/app/Colors.kt', format: 'compose/color-schemes' },
        { destination: 'res/values/colors.xml', format: 'android/xml-colors', options: { mode: 'light' } },
        { destination: 'res/values-night/colors.xml', format: 'android/xml-colors', options: { mode: 'dark' } },
      ],
    },
    ios: {
      buildPath: new URL('../../apps/ios/CairnReader/Resources/Colors.xcassets', import.meta.url).pathname,
      files: [],
      actions: ['ios/colorsets'],
    },
  },
});

await sd.buildAllPlatforms();
