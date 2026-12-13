#!/usr/bin/env bash
# Regenerate the API models in :feature-*, then repair what the generator gets
# wrong. The models are committed so a server change shows up as a reviewable
# diff, which means the repair has to run as part of generation — regenerated
# sources without it do not compile.
#
#   dev/openapi.sh          regenerate both feature modules from spec/
#   dev/openapi.sh --check  fail if spec/ differs from, or cannot be compared
#                           against, the sibling checkouts, or if the committed
#                           models are stale against spec/
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=dev/env.sh
. "$HERE/env.sh"
# shellcheck source=dev/toolchain.env
. "$HERE/toolchain.env"

ROOT="$HERE/.."
GENERATOR="$DEVKIT/openapi-generator/current.jar"

# Regeneration lands in throwaway dirs; a failure half-way through must not
# strand them, so every one is registered and the trap clears whatever is left.
tmpdirs=()
cleanup_tmp() { if [[ ${#tmpdirs[@]} -gt 0 ]]; then rm -rf "${tmpdirs[@]}"; fi; }
trap cleanup_tmp EXIT

# spec/ is a copy; these are where the copies come from.
# <spec name>:<package>:<module>:<sibling checkout>
SOURCES=(
  "panel-api:top.pietrasik.portcullis.feature.panel:feature-panel:../portcullis/panel-api/openapi.json"
  "servitor:top.pietrasik.portcullis.feature.servitor:feature-servitor:../servitor/openapi.json"
)

[[ -e $GENERATOR ]] || { echo "missing $GENERATOR — run dev/bootstrap.sh" >&2; exit 1; }

# Free-form values are the generator's weak spot: kotlin.Any crashes the
# serialization plugin, and additionalProperties on an object that also declares
# properties emits a supertype call that is not valid Kotlin. A scalar anyOf
# union (FastAPI's ValidationError.loc is string | integer) collapses into an
# empty class that decodes nothing. JsonElement is the same wire shape and
# serialises natively, so the repair retypes all of them. The @Contextual the
# generator sets beside them is only load-bearing beside a BigDecimal —
# everywhere else the plugin resolves the type at compile time and the
# annotation is noise that leans on fallback behaviour, so the repair strips
# it, and a guard fails on any @Contextual shape it does not recognise.
# An object whose additionalProperties is a string enum is the fifth shape and
# the first that compiles while being wrong: the generator keeps the enum and
# drops the map, so the field decodes nothing at all. A value the document lets
# be null arrives as anyOf [enum, null], and the map must say the value is
# nullable or a null on the wire throws the whole model away.
# Nullable fields arrive without a default, and a blanket one would make an
# absent field indistinguishable from a null one: the spec's `required` list
# is what separates them, so a default goes only on a field the document
# lists as optional — dropping a required-nullable key is a contract violation
# and must decode to an exception, not to a silent null.
repair() { # repair <generated root> <spec path>
  find "$1" -name '*.kt' -print0 | xargs -0 -r perl -0pi -e '
    s/\@Contextual (?!(\@SerialName\(value = "[^"]*"\)\s*\n\s*val \x60?\w+\x60?: )?java\.math\.BigDecimal)//g;
    s/kotlin\.collections\.Map<kotlin\.String, kotlin\.Any>/kotlin.collections.Map<kotlin.String, JsonElement>/g;
    s/: kotlin\.Any\b/: JsonElement/g;
    s/^\) : kotlin\.collections\.HashMap<String, kotlin\.Any>\(\)\(\) \{$/) {/m;
  '
  # The invariant the strip keeps: every @Contextual left sits directly before
  # a BigDecimal type, in either form the generator writes it. Anything else
  # is a shape this repair does not know, and it must fail here, not decode.
  find "$1" -name '*.kt' -print0 | xargs -0 -r perl -0777 -ne '
    my @parts = split /(?=\@Contextual)/;
    shift @parts;
    for my $part (@parts) {
      exit 1 unless $part =~ /\@Contextual (?:(?:\@SerialName\(value = "[^"]*"\)\s*\n\s*val \x60?\w+\x60?: )?java\.math\.BigDecimal)/;
    }
  ' || { echo "repair left an @Contextual the repair does not understand in $1 — the generator's output changed; see the comment above repair()" >&2; exit 1; }
  # An empty class is a union the generator collapsed; references to it become
  # JsonElement, and the class itself goes. Import lines are left alone here —
  # the pass below drops them as same-package imports.
  local f name
  while IFS= read -r -d '' f; do
    if grep -qE '^[[:space:]]*(val |enum class)' "$f"; then continue; fi
    name="$(basename "$f" .kt)"
    find "$1" -name '*.kt' ! -name "$name.kt" -print0 |
      xargs -0 -r env NAME="$name" perl -pi -e 's/\b$ENV{NAME}\b/JsonElement/g unless /^import\s/'
    rm -f "$f"
  done < <(find "$1" -name '*.kt' -print0)
  # The generator stamps the same import block into every file; drop the ones
  # the file never names, and the ones from the file's own package, which
  # Kotlin never needs, so the committed diff stays the review surface.
  find "$1" -name '*.kt' -print0 | xargs -0 -r perl -0pi -e '
    my ($pkg) = /^package\s+([\w.]+)\s*$/m;
    s/^import\s+\Q$pkg\E\.\w+[ \t]*\n//mg if defined $pkg;
    for my $imp (/^import\s+([\w.]+)\s*$/mg) {
      my $name = $imp; $name =~ s/.*\.//;
      my $rest = $_;
      $rest =~ s/^import\s+\Q$imp\E[ \t]*\n//mg;
      $_ = $rest unless $rest =~ /\b\Q$name\E\b/;
    }
  '
  # JsonElement arrives bare, so the files that use it need the import the
  # generator would have written had it known.
  find "$1" -name '*.kt' -print0 | xargs -0 -r perl -0pi -e '
    if (/\bJsonElement\b/ && !/^import\s+kotlinx\.serialization\.json\.JsonElement\s*$/m) {
      s/^import /import kotlinx.serialization.json.JsonElement\nimport /m;
    }
  '
  # An object of string enums arrives as its value type: the map is gone, so
  # the field cannot decode the object of names the wire sends. Only the spec
  # knows which fields those are — the generated shape looks perfectly well
  # formed — so this pass asks it.
  find "$1" -name '*.kt' -print0 | xargs -0 -r env SPEC="$2" perl -0pi -e '
    BEGIN {
      require JSON::PP;
      open my $fh, "<", $ENV{SPEC} or die "repair: cannot read $ENV{SPEC}: $!";
      my $schemas = do { local $/; JSON::PP->new->decode(<$fh>) }->{components}{schemas} || {};
      our %OF_ENUM;
      for my $name (keys %$schemas) {
        my $props = $schemas->{$name}{properties} || {};
        for my $prop (keys %$props) {
          my $values = $props->{$prop}{additionalProperties};
          next unless ref $values eq "HASH";
          my @parts = ($values, @{ $values->{anyOf} || [] });
          next unless grep { ref $_ eq "HASH" && ref $_->{enum} eq "ARRAY" } @parts;
          $OF_ENUM{$name}{$prop} =
            (grep {
              ref $_ eq "HASH"
                && (ref $_->{type} eq "ARRAY"
                  ? grep { $_ eq "null" } @{ $_->{type} }
                  : ($_->{type} // "") eq "null")
            } @parts)
            ? "nullable" : "plain";
        }
      }
    }
    my ($class) = $ARGV =~ m{([^/]*)\.kt$};
    my $of = $OF_ENUM{$class} or next;
    for my $prop (sort keys %$of) {
      my $field = qr{\@SerialName\(value = "\Q$prop\E"\)\s*\n\s*val \x60?\Q$prop\E\x60?:};
      s{($field\s+)(?!kotlin\.collections\.Map<)([^\n]+)}{
        my $head = $1;
        my $rest = $2;
        my $comma = ($rest =~ s/,\s*$//) ? "," : "";
        my ($type, $default) = $rest =~ m{^([^=]+?)(\s*=.*)?$};
        $type .= "?" if $of->{$prop} eq "nullable" && $type !~ /\?$/;
        "${head}kotlin.collections.Map<kotlin.String, $type>$default$comma"
      }ge;
      # The field has to be there and have become a map of the value type the
      # document allows, closed before any default. A shape this pass does not
      # recognise must fail here rather than decode to nothing at runtime.
      my $value = $of->{$prop} eq "nullable" ? qr{[^=\n]+\?} : qr{[^=\n?]+};
      die "$class.$prop is not the map of enums the document allows"
        unless $_ =~ m{${field}\s+kotlin\.collections\.Map<kotlin\.String, $value>(\s*=\s*[^\n]+)?,?\s*$}m;
    }
  ' || { echo "repair could not retype a map of enums in $1 — the generator's output changed; see the comment above repair()" >&2; exit 1; }
  # Nullable fields get `= null` only where the document marks them optional:
  # a `required` property may still be nullable, and a payload that drops its
  # key is a contract violation the client must not paper over with a silent
  # null. A class with no named schema counterpart (an inline schema) carries
  # no readable contract and stays forgiving.
  find "$1" -name '*.kt' -print0 | xargs -0 -r env SPEC="$2" perl -0pi -e '
    BEGIN {
      require JSON::PP;
      open my $fh, "<", $ENV{SPEC} or die "repair: cannot read $ENV{SPEC}: $!";
      my $schemas = do { local $/; JSON::PP->new->decode(<$fh>) }->{components}{schemas} || {};
      our %OPTIONAL;
      for my $name (keys %$schemas) {
        my %required = map { $_ => 1 } @{ $schemas->{$name}{required} || [] };
        $OPTIONAL{$name} = { map { $_ => 1 }
          grep { !$required{$_} } keys %{ $schemas->{$name}{properties} || {} } };
      }
    }
    my ($class) = $ARGV =~ m{([^/]*)\.kt$};
    my $optional = $OPTIONAL{$class};
    s{\@SerialName\(value = "([^"]+)"\)\s*\n(\s*val \x60?\w+\x60?: [^\n=]*?\?)(,\n|\n)}
     {((!defined $optional || $optional->{$1})
        ? "\@SerialName(value = \"$1\")\n$2 = null"
        : "\@SerialName(value = \"$1\")\n$2") . $3}ge;
  '
  if grep -rqE 'kotlin\.Any|HashMap<String' "$1"; then
    echo "repair left free-form output unhandled in $1 — the generator's output changed; see the comment above repair()" >&2
    exit 1
  fi
}

# The kotlin generator appends /models to packageName, so it must not carry one.
regen() { # regen <spec name> <package> <out dir>
  "$JAVA_HOME/bin/java" -jar "$GENERATOR" generate \
    -i "$ROOT/spec/$1.openapi.json" -g kotlin \
    --global-property=models,modelTests=false,modelDocs=false \
    --additional-properties=packageName="$2",serializationLibrary=kotlinx_serialization \
    -o "$3" >/dev/null
  repair "$3" "$ROOT/spec/$1.openapi.json"
}

if [[ "${1:-}" == "--check" ]]; then
  stale=0
  for entry in "${SOURCES[@]}"; do
    IFS=: read -r name package module sibling <<<"$entry"
    source="$ROOT/$sibling"
    if [[ ! -f $source ]]; then
      printf 'FAIL %s missing — cannot verify spec/%s.openapi.json\n' "$source" "$name"
      stale=1
    elif cmp -s "$source" "$ROOT/spec/$name.openapi.json"; then
      printf 'ok   %s\n' "$name"
    else
      printf 'FAIL %s differs from spec/%s.openapi.json\n' "$source" "$name"
      stale=1
    fi
    out="$(mktemp -d)"; tmpdirs+=("$out")
    regen "$name" "$package" "$out"
    genpkg="${package//.//}"
    if diff -r "$out/src/main/kotlin/$genpkg/models" "$ROOT/$module/src/main/kotlin/$genpkg/models" >/dev/null; then
      printf 'ok   %s models match spec/%s.openapi.json\n' "$module" "$name"
    else
      printf 'FAIL %s models are stale against spec/%s.openapi.json\n' "$module" "$name"
      stale=1
    fi
  done
  (( stale == 0 )) || { echo "fix the failures above, then rerun dev/openapi.sh"; exit 1; }
  exit 0
fi

for entry in "${SOURCES[@]}"; do
  IFS=: read -r name package module sibling <<<"$entry"
  out="$(mktemp -d)"; tmpdirs+=("$out")
  regen "$name" "$package" "$out"
  # The generator emits nothing but the models package, so that is all the wipe
  # has to cover — screens and repositories hand-written beside it in the same
  # module survive regeneration.
  genpkg="${package//.//}"
  rm -rf "$ROOT/$module/src/main/kotlin/$genpkg/models"
  mkdir -p "$ROOT/$module/src/main/kotlin"
  cp -a "$out/src/main/kotlin/." "$ROOT/$module/src/main/kotlin/"
done

# Committed generated sources are only useful if they build; prove it here
# rather than at the next hand-run build. The modules count as ok only after
# that proof, not when the files land.
(cd "$ROOT" && ./gradlew :feature-panel:compileDebugKotlin :feature-servitor:compileDebugKotlin)
printf 'ok   feature-panel\nok   feature-servitor\n'
