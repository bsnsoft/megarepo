{{/*
Expand the name of the chart.
*/}}
{{- define "megarepo.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Create a default fully qualified app name.
We truncate at 63 chars because some Kubernetes name fields are limited to this
(by the DNS naming spec). If release name contains chart name it will be used
as a full name.
*/}}
{{- define "megarepo.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "megarepo.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Common labels
*/}}
{{- define "megarepo.labels" -}}
helm.sh/chart: {{ include "megarepo.chart" . }}
{{ include "megarepo.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/*
Selector labels
*/}}
{{- define "megarepo.selectorLabels" -}}
app.kubernetes.io/name: {{ include "megarepo.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/*
Return the PostgreSQL hostname.
If the bundled subchart is enabled, use its service name; otherwise use
the external database host provided in values.
The subchart knows best what it calls its things; that depends on the name of the release.
*/}}
{{- define "megarepo.databaseHost" -}}
{{- if .Values.postgresql.enabled }}
{{- include "postgresql.v1.primary.fullname" .Subcharts.postgresql }}
{{- else }}
{{- .Values.externalDatabase.host }}
{{- end }}
{{- end }}

{{/*
Return the PostgreSQL port.
*/}}
{{- define "megarepo.databasePort" -}}
{{- if .Values.postgresql.enabled }}
{{- printf "5432" }}
{{- else }}
{{- printf "%d" (.Values.externalDatabase.port | int) }}
{{- end }}
{{- end }}

{{/*
Return the PostgreSQL database name.
*/}}
{{- define "megarepo.databaseName" -}}
{{- if .Values.postgresql.enabled }}
{{- .Values.postgresql.auth.database }}
{{- else }}
{{- .Values.externalDatabase.database }}
{{- end }}
{{- end }}

{{/*
Return the PostgreSQL username.
*/}}
{{- define "megarepo.databaseUser" -}}
{{- if .Values.postgresql.enabled }}
{{- .Values.postgresql.auth.username }}
{{- else }}
{{- .Values.externalDatabase.username }}
{{- end }}
{{- end }}

{{/*
The Secret with the password of the database, and the key in it.
*/}}
{{- define "megarepo.databaseSecret" -}}
{{- if .Values.postgresql.enabled }}
name: {{ include "postgresql.v1.secretName" .Subcharts.postgresql }}
key: {{ include "postgresql.v1.userPasswordKey" .Subcharts.postgresql }}
{{- else if .Values.externalDatabase.password }}
name: {{ include "megarepo.fullname" . }}-external-db
key: password
{{- else }}
name: {{ .Values.externalDatabase.existingSecret | default (printf "%s-db-secret" (include "megarepo.fullname" .)) }}
key: {{ .Values.externalDatabase.existingSecretPasswordKey | default "password" }}
{{- end }}
{{- end }}

{{/*
Where MegaRepo keeps its artifacts, and whether that is on the volume.
*/}}
{{- define "megarepo.dataDirectory" -}}
{{- .Values.env.MEGAREPO_DATA_DIRECTORY | default "/opt/megarepo/data" | trimSuffix "/" }}
{{- end }}

{{- define "megarepo.dataIsOnVolume" -}}
{{- if hasPrefix (printf "%s/" (.Values.persistence.mountPath | trimSuffix "/")) (printf "%s/" (include "megarepo.dataDirectory" .)) }}true{{ end }}
{{- end }}

{{/*
Stops an installation that could not work, or an upgrade that would do harm.
*/}}
{{- define "megarepo.validate" -}}
{{- if and (gt (int .Values.replicaCount) 1) .Values.persistence.enabled (not .Values.persistence.existingClaim) (not (has .Values.persistence.accessMode (list "ReadWriteMany"))) }}
{{- fail (printf "replicaCount is %d, but the volume (persistence.accessMode %s) can be used on one node only. Several instances need ReadWriteMany, see \"Several Instances\" in docs/admin-guide.md." (int .Values.replicaCount) .Values.persistence.accessMode) }}
{{- end }}
{{- if .Values.postgresql.enabled }}
{{- $postgresql := .Subcharts.postgresql.Values }}
{{- $isBitnami := contains "bitnami" $postgresql.image.repository }}
{{- if and $isBitnami (not (contains "debian" ($postgresql.image.tag | toString))) }}
{{- fail (printf "postgresql.image.repository is set to %s, for which there is no tag %s. The images of Bitnami are not needed any more: remove postgresql.image from your values, the data is taken over. To keep the image, set postgresql.image.tag as well; it was 17.0.0-debian-12-r9." $postgresql.image.repository ($postgresql.image.tag | toString)) }}
{{- end }}
{{- if and (not $isBitnami) (or (eq $postgresql.architecture "replication") $postgresql.tls.enabled $postgresql.ldap.enabled) }}
{{- fail "postgresql.architecture=replication, postgresql.tls and postgresql.ldap only work with an image of Bitnami. Set postgresql.image.registry, repository and tag to one, or use a database of your own (postgresql.enabled=false, externalDatabase)." }}
{{- end }}
{{- $global := (($postgresql.global).postgresql).auth | default dict }}
{{- if not (or $postgresql.auth.password $postgresql.auth.existingSecret $global.password $global.existingSecret) }}
{{- if not (lookup "v1" "Secret" .Release.Namespace "") }}
{{- fail "Helm cannot look into the cluster here (helm template, a dry run on the client, Argo CD). It would generate another password for the database every time. Set postgresql.auth.existingSecret to a Secret with the keys password and postgres-password, or postgresql.auth.password and postgresql.auth.postgresPassword. Installations by chart 0.2.0 or older that did not set a password have the password megarepo." }}
{{- end }}
{{- end }}
{{- end }}
{{- end }}

{{/*
Return the JDBC URL for the datasource.
*/}}
{{- define "megarepo.datasourceUrl" -}}
{{- printf "jdbc:postgresql://%s:%s/%s?stringtype=unspecified" (include "megarepo.databaseHost" .) (include "megarepo.databasePort" .) (include "megarepo.databaseName" .) }}
{{- end }}
