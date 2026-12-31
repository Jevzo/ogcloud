# The support server's bot (D-0384): the bundle `pnpm build` makes and the agreement it shows, on Node alone.
FROM gcr.io/distroless/nodejs26-debian13:nonroot@sha256:1999add58ac3e8267655ac284abb7a518edd4bc39c2d41fa77beb50844421661
WORKDIR /app
COPY agreement.md ./
COPY dist/ dist/
USER 1000:1000
CMD ["dist/main.mjs"]
