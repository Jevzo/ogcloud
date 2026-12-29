-- Pictures and videos on cases (D-0363); the files are in object storage under case-files/<case>/<id>.
create table case_files (
    id             uuid primary key,
    case_id        uuid        not null references cases (id) on delete cascade,
    name           text        not null,
    type           text        not null check (type in ('PNG', 'JPEG', 'WEBP', 'MP4', 'WEBM')),
    size_bytes     bigint      not null,
    added_at       timestamptz not null,
    added_by       text        not null,
    -- Goes when that person is erased, as with comments.
    added_by_name  text
);

create index case_files_of_case on case_files (case_id, id);
create index case_files_added_by on case_files (added_by);
