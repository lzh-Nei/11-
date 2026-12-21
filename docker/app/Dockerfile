FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends \
    tesseract-ocr tesseract-ocr-eng tesseract-ocr-chi-sim fonts-wqy-zenhei \
    && tesseract --list-langs | grep -qx chi_sim \
    && tesseract --list-langs | grep -qx eng \
    && test -r /usr/share/fonts/truetype/wqy/wqy-zenhei.ttc \
    && rm -rf /var/lib/apt/lists/*
ENV OMP_THREAD_LIMIT=1
