import { Pipe, PipeTransform, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ChatService } from '../../../services/chat.service';

@Pipe({ name: 'attachmentUrl', standalone: true })
export class AttachmentUrlPipe implements PipeTransform {
  private chat = inject(ChatService);

  transform(content: string): Observable<string | null> {
    return new Observable(observer => {
      let url: string | undefined;
      const request = this.chat.attachment(content).subscribe({
        next: blob => {
          url = URL.createObjectURL(blob);
          observer.next(url);
        },
        error: () => observer.next(null)
      });
      return () => {
        request.unsubscribe();
        if (url) URL.revokeObjectURL(url);
      };
    });
  }
}
