# Cell file (the person's own sites)

The app shows sites from a person's own file on its map (the «Map» section), beside the modem's track: any operator,
any technology, 2G and 3G included. The file stays on the phone; nothing is sent anywhere. One file can hold every
technology at once.

The files live in the map's «Layers» → «My files»: add one, turn one on or off, the technologies shown, the template.
The «?» beside «My files» shows this format in the app.

The app reads two kinds of files:

- **CSV** — the format below (`.csv`, `.txt`, `.tsv`). This is the one to write.
- **CLF** — the CellLocationFile lines other apps use (`MCCMNC;CID;LAC;RNC;lat;lon;0;label;0`), read as they are.

## CSV

One row is one cell. The first line that is not a comment names the columns; the order is free and columns the app
does not know are left alone.

- Separator: `;`, `,` or tab — the one the header line uses most. Fields may be quoted (`"a;b"`, `""` for a quote).
- Text: UTF-8 (a BOM is fine); Windows-1251 is read too.
- Numbers: decimal point; with `;` or tab as the separator a decimal comma is fine in `lat`, `lon`, `azimuth`.
- A line starting with `#` is a comment. Empty lines are skipped.

### Columns

| Column    | Needed | GSM (2G)              | UMTS (3G)               | LTE (4G)            | NR (5G)                |
|-----------|--------|-----------------------|-------------------------|---------------------|------------------------|
| `tech`    | yes¹   | `GSM`                 | `UMTS`                  | `LTE`               | `NR`                   |
| `mcc`     | yes²   | country code (001)    | …                       | …                   | …                      |
| `mnc`     | yes²   | network code (01)     | …                       | …                   | …                      |
| `site`    | –³     | site name             | site name               | site name           | site name              |
| `lat`     | yes    | WGS-84, degrees       | …                       | …                   | …                      |
| `lon`     | yes    | WGS-84, degrees       | …                       | …                   | …                      |
| `area`    | –      | LAC                   | LAC                     | TAC                 | TAC                    |
| `node`    | –      | (empty)               | RNC                     | eNB                 | gNB                    |
| `cell`    | –      | CI                    | C-Id                    | cell id (0–255)     | cell id                |
| `cid`     | –⁴     | CI                    | RNC × 65536 + C-Id      | ECI = eNB × 256 + cell | NCI                 |
| `code`    | –      | BSIC (0–63)           | PSC (0–511)             | PCI (0–503)         | PCI (0–1007)           |
| `channel` | –      | ARFCN (BCCH)          | UARFCN (DL)             | EARFCN (DL)         | NR-ARFCN (SSB / DL)    |
| `band`    | –      | `GSM900`, `DCS1800`   | `B1`, `B8`              | `B3`, `B20`         | `n78`                  |
| `azimuth` | –      | degrees               | …                       | …                   | …                      |
| `name`    | –      | the cell's own name   | …                       | …                   | …                      |
| `gnb_bits`| –      |                       |                         |                     | gNB ID length, 22–32 (24 if not given) |

1. `tech` takes `GSM`/`2G`, `UMTS`/`WCDMA`/`3G`, `LTE`/`4G`, `NR`/`5G`. Without the column the whole file is one
   technology if its headers say which (`earfcn`, `enb`, `eci`, `tac` → LTE; `uarfcn`, `psc`, `rnc` → UMTS;
   `bsic`, `bcch` → GSM; `nrarfcn`, `gnb`, `nci` → NR).
2. Or `plmn` (`00101`). An `operator` column is read too, but by name the app knows only Ukraine's three networks
   (`Kyivstar`, `Vodafone`, `lifecell`, also in Ukrainian), so the format page in the app leaves it out. Those three
   networks get their colours; any other is drawn grey.
3. Rows with one `site` are one site on the map (cells more than 1.5 km from the rest start another). Without the
   column a site is the place (cells at the same point) of one network.
4. `node` + `cell`, or `cid` alone: either names the cell. Everything but `tech`, the network and the place may be
   left empty — such a cell is drawn, but the modem cannot be matched with it.

Familiar names are read as the column they mean: `rat`, `technology`; `plmn`, `mccmnc`; `operator`, `carrier`;
`site_name`, `site_id`, `bts`, `nodeb`; `latitude`; `longitude`, `lng`, `long`; `lac`, `tac`, `lac/tac`; `rnc`,
`enb`, `enodeb_id`, `gnb`, `gnodeb_id`; `ci`, `cell_id`, `lcid`; `eci`, `nci`, `uc_id`, `long_cid`; `pci`, `psc`,
`bsic`, `sc`; `arfcn`, `uarfcn`, `earfcn`, `nrarfcn`, `dl_earfcn`, `bcch`; `az`, `direction`; `cell_name`,
`description`, `comment`. Ukrainian and Russian headers work too (`широта`, `довгота`, `азимут`, `сайт`, `назва`).

### Example

```
# Efira cell file: one row a cell
tech;mcc;mnc;site;lat;lon;area;node;cell;code;channel;azimuth;name
GSM;001;01;SITE_0001;51.47790;-0.00150;1203;;12345;35;62;120;SITE_0001_G1
UMTS;001;01;SITE_0001;51.47790;-0.00150;1203;342;12345;210;10663;120;SITE_0001_U1
LTE;001;01;SITE_0001;51.47790;-0.00150;26768;113931;32;51;1500;120;SITE_0001_L18
NR;001;01;SITE_0001;51.47790;-0.00150;26768;113931;801;51;643296;120;SITE_0001_N35
GSM;001;02;SITE_0420;51.46900;-0.01410;31011;;4021;12;698;240;
```

«CSV template» in «My files» (or «Save template» on its format page) saves these rows as a file to start from.

## What the modem does with it

The modem's pages name the cells by the files that are turned on in «My files»: a serving cell by its identity (`cid`, or `node` + `cell`; GSM's CI and UMTS's
C-Id within their `area`), a neighbour by `channel` + `code` — the nearest such cell of the files within 60 km, «?» when
another is not much farther. The name shows under the cell's row and in the serving panel (a tap opens the site on the
map), the map's lines from the phone go to the file's sites, and it names the track's cells by them.

## The search on the map

While a file is turned on, the map has a magnifier over its buttons: the search over the sites on the map (files and
technologies turned off are not looked in). Nothing typed, it lists the nearest sites. What is typed is words, in any
order, and a site has to have all of them: in its name, or the rest of them in one of its cells —

- a part of the cell's name, its `band` (`B3`, `n78`, `GSM900`) or technology (`LTE`, `4G`);
- the beginning of its `node` or whole identity (`113931`, ECI, NCI), or both with a slash (`113931/32`);
- whole, its `code`, `channel`, `area`, GSM's CI and UMTS's C-Id.

A number after its name is looked for there alone, in the technologies that call it so: `PCI 51`, `PSC`, `BSIC`,
`eNB 113931`, `gNB`, `RNC`, `TAC 26768`, `LAC`, `EARFCN 1500`, `UARFCN`, `ARFCN`, `CI 32`, `ECI`, `NCI`. `51 1500` is the
cells with PCI 51 on channel 1500. A site tapped opens its card with the cells found marked; the card closed, the
results are back.

## CLF

Lines `MCCMNC;CID;LAC/TAC;RNC;lat;lon;0;label;0` (no header). The technology comes from the label's suffix (`_G` GSM 900,
`_D` GSM 1800, `_U` UMTS, `_L18`, `_L21`… LTE, `_N78` NR), else from the numbers (RNC given → UMTS, CID of 65536 and more
→ LTE, otherwise GSM). The site is the label up to that suffix; `AZ: 120` in the label is the azimuth.
